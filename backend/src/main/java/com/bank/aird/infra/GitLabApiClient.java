package com.bank.aird.infra;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.entity.MrReviewNote;
import com.bank.aird.enums.AncestryState;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * GitLab REST 客户端（OkHttp 封装，对齐 07 §4 / §14.6 / §16.7）。
 *
 * <p><b>Mock 模式为必需可运行能力</b>（{@code app.gitlab.mock=true}，默认 true）：返回模拟响应并记录调用，
 * 使模式A 全链路（建分支/提交/建MR/回查）在无真实 GitLab 时也能跑通并写库。真实模式走 OkHttp 真调，
 * REST base = {@code /api/v4}，鉴权头 {@code PRIVATE-TOKEN}。</p>
 *
 * <p>凭据由调用方经 {@code credentialRef} 解析后以 {@code token} 传入，本类不落库明文。</p>
 */
@Component
public class GitLabApiClient {

    private static final Logger log = LoggerFactory.getLogger(GitLabApiClient.class);
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    /** diff 端点每页条数（GitLab 默认 20，这里按最大合理值取，减少往返）。 */
    private static final int DIFF_PAGE_SIZE = 100;
    /** 翻页上限：一个 commit 最多 100 页 × 100 条，超过只可能是上游异常地把同一页反复返回。 */
    private static final int MAX_DIFF_PAGES = 100;

    /** discussions 每页条数：GitLab 默认 20，取 100 减少往返（AC20 的"250 条 → 3 次请求"按它算）。 */
    private static final int DISCUSSION_PAGE_SIZE = 100;

    /**
     * discussions 翻页上限（护栏思路同 {@link #MAX_DIFF_PAGES}）。
     *
     * <p>为什么必须有：{@code callDiscussionPages} 的终止条件之一是"本页不满即停"，
     * 它依赖上游<b>如实</b>按 per_page 切片。若某个版本忽略 per_page 永远返满页，
     * 没有上限就是死循环——一次同步把线程和连接全占住。50 页 × 100 条 = 5000 条，
     * 远超单个 MR 的意见量，触顶即 WARN 并停，按"部分结果"返回。</p>
     */
    private static final int MAX_DISCUSSION_PAGES = 50;

    private final GitLabConfig gitLabConfig;
    private final ObjectMapper mapper = new ObjectMapper();

    // ---------- Mock 状态（内存，仅 mock 模式使用） ----------
    private final Map<String, Map<String, BranchInfo>> mockBranches = new ConcurrentHashMap<>();
    private final Map<String, CommitInfo> mockCommits = new ConcurrentHashMap<>();
    /** Mock：分支 → (路径 → 内容)，供恢复任务核对内容哈希。 */
    private final Map<String, Map<String, String>> mockBranchFiles = new ConcurrentHashMap<>();
    private final Map<String, MrInfo> mockMrs = new ConcurrentHashMap<>();
    /** MR 描述快照（mock：供「MR 互带回填」断言用）。 */
    private final Map<String, String> mockMrDescriptions = new ConcurrentHashMap<>();
    /** MR 源分支（mock：键 mrKey → source_branch），供恢复任务「按分支查是否已有 open MR」。 */
    private final Map<String, String> mockMrSources = new ConcurrentHashMap<>();
    /** MR approve 状态快照（mock：供认领感知测试驱动 approve/unapprove）。 */
    private final Map<String, ApprovalsInfo> mockMrApprovals = new ConcurrentHashMap<>();
    /**
     * MR discussions 原始 JSON（mock：键 discussionKey）。
     *
     * <p><b>为什么存 raw {@link JsonNode} 而不是解析好的 {@link DiscussionNote}</b>：
     * 若 mock 直接给出解析结果，解析那段代码在 mock 模式下<b>一次都不会执行</b>——
     * 于是字段读错（例如把 {@code author.username} 读成 {@code user.username}）在 100%
     * 的 mock 用例里全绿，只有上真机才炸。存原始 JSON，mock 与真实模式共用同一段解析。</p>
     */
    private final Map<String, List<JsonNode>> mockDiscussions = new ConcurrentHashMap<>();
    /** discussions 失败注入（mock：键 discussionKey → 错误原因），供"拉取失败不写半截"用例。 */
    private final Map<String, String> mockDiscussionErrors = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> mockMrSeq = new ConcurrentHashMap<>();
    /** compare 结果（mock：键 compareKey）。V37 起回查判「相对基线有没有交付」，测试要能驱动它。 */
    private final Map<String, CompareInfo> mockCompares = new ConcurrentHashMap<>();
    /** compare 失败注入（mock：键 compareKey → 错误原因），用来验证「未知 ≠ 没有差异」。 */
    private final Map<String, String> mockCompareErrors = new ConcurrentHashMap<>();
    /** 归档结果（mock：键 archiveKey(projectRef, ref)），供 E3 的代码树对账（V40）播种。 */
    private final Map<String, byte[]> mockArchives = new ConcurrentHashMap<>();
    /** 归档失败注入（mock：键 archiveKey → 错误原因），用来验证「未取得 ≠ 不存在」。 */
    private final Map<String, String> mockArchiveErrors = new ConcurrentHashMap<>();
    private final List<String> callLog = new ArrayList<>();

    private volatile OkHttpClient httpClient;

    public GitLabApiClient(GitLabConfig gitLabConfig) {
        this.gitLabConfig = gitLabConfig;
    }

    public boolean isMock() {
        return gitLabConfig.isMock();
    }

    // ---------- 能力清单（对齐 §4.1） ----------

    /** 建分支。 */
    public BranchInfo createBranch(String projectRef, String branchName, String fromRef, String token) {
        if (isMock()) {
            String head = fullSha(projectRef + "|" + branchName + "|" + fromRef);
            if (!mockCommits.containsKey(commitKey(projectRef, head))) {
                mockCommits.put(commitKey(projectRef, head), new CommitInfo(true, head, null, null,
                        null, null, "init " + branchName, 0, List.of()));
            }
            mockBranches.computeIfAbsent(projectRef, k -> new ConcurrentHashMap<>())
                    .put(branchName, new BranchInfo(true, branchName, head));
            record("createBranch " + projectRef + " " + branchName + " from " + fromRef);
            return new BranchInfo(true, branchName, head);
        }
        String url = base() + "/projects/" + enc(projectRef) + "/repository/branches"
                + "?branch=" + enc(branchName) + "&ref=" + enc(fromRef == null ? "main" : fromRef);
        JsonNode node;
        try {
            node = call("POST", url, null, token);
        } catch (BusinessException createFailed) {
            // 「分支已存在」对建分支是<b>幂等成功</b>，不是故障：模式A 失败重试会再走一次建分支，
            // 如果这里把 400 当失败抛出，用户的每次重试都会卡在同一个地方。
            // 判据不走上游状态码（不同 GitLab 版本对「已存在」返回 400/409 并不一致），
            // 而是<b>回查</b>：查得到就是已经有了，查不到才是真失败。
            try {
                BranchInfo existing = getBranch(projectRef, branchName, token);
                if (existing.exists()) {
                    log.debug("建分支命中已存在（幂等成功）：{} {}", projectRef, branchName);
                    return existing;
                }
            } catch (BusinessException lookupFailed) {
                // 回查也失败（典型是鉴权失败）：抛<b>建分支的原始失败</b>，它更能说明问题
                throw createFailed;
            }
            throw createFailed;
        }
        if (node == null) {
            return getBranch(projectRef, branchName, token);
        }
        return new BranchInfo(true, node.path("name").asText(branchName),
                node.path("commit").path("id").asText(null));
    }

    /** 提交产物（Commits API：可设 author，committer 由 push 账号决定）。 */
    public CommitPublisher.CommitResult commitFiles(String projectRef, String branchName, String message,
                                                    List<CommitPublisher.FileBlob> files,
                                                    CommitPublisher.GitAuthor author, String token) {
        List<CommitPublisher.FileBlob> safeFiles = files == null ? List.of() : files;
        if (isMock()) {
            StringBuilder seed = new StringBuilder(projectRef).append('|').append(branchName)
                    .append('|').append(message).append('|').append(safeFiles.size());
            List<String> paths = new ArrayList<>();
            for (CommitPublisher.FileBlob f : safeFiles) {
                paths.add(f.filePath());
                seed.append('|').append(f.filePath());
            }
            String sha = fullSha(seed.toString());
            // 【如实语义·P0】committer 由<b>实际鉴权凭据</b>决定（而非恒等于 author）：
            //   个人凭据（token ≠ 服务账号 Token）→ committer = author（= 牵头人本人）；
            //   服务账号/回退 Token（token == 服务账号 Token）→ committer = <b>服务账号</b>。
            // 真实 GitLab 中 committer = 执行 API 调用的账号；如此 E2E 才能暴露「committer 实为服务账号」。
            String authorName = author == null ? null : author.name();
            String authorEmail = author == null ? null : author.email();
            String committerName = authorName;
            String committerEmail = authorEmail;
            if (isServiceAccountToken(token)) {
                committerName = gitLabConfig.getServiceAccountName();
                committerEmail = gitLabConfig.getServiceAccountEmail();
            }
            mockCommits.put(commitKey(projectRef, sha), new CommitInfo(true, sha,
                    authorName, authorEmail, committerName, committerEmail,
                    message, safeFiles.size(), paths));
            mockBranches.computeIfAbsent(projectRef, k -> new ConcurrentHashMap<>())
                    .put(branchName, new BranchInfo(true, branchName, sha));
            // 内容也留下：恢复任务要按「分支上的真实内容」算哈希去认领一次提交，
            // 只留路径的话 mock 下这条路径永远只能判「不一致」，测试也就测不出真东西。
            Map<String, String> branchFiles =
                    mockBranchFiles.computeIfAbsent(branchKey(projectRef, branchName),
                            k -> new ConcurrentHashMap<>());
            for (CommitPublisher.FileBlob f : safeFiles) {
                if ("delete".equalsIgnoreCase(f.action())) {
                    branchFiles.remove(f.filePath());
                } else {
                    branchFiles.put(f.filePath(), f.content() == null ? "" : f.content());
                }
            }
            record("commitFiles " + projectRef + " " + branchName + " files=" + safeFiles.size());
            return new CommitPublisher.CommitResult(sha, endpoint() + "/commit/" + sha, safeFiles.size());
        }
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("branch", branchName);
        body.put("commit_message", message);
        if (author != null) {
            body.put("author_name", author.name());
            body.put("author_email", author.email());
        }
        List<Map<String, Object>> actions = new ArrayList<>();
        for (CommitPublisher.FileBlob f : safeFiles) {
            Map<String, Object> a = new java.util.LinkedHashMap<>();
            a.put("action", f.action() == null ? "create" : f.action());
            a.put("file_path", f.filePath());
            a.put("content", f.content() == null ? "" : f.content());
            actions.add(a);
        }
        body.put("actions", actions);
        JsonNode node = call("POST", base() + "/projects/" + enc(projectRef) + "/repository/commits",
                toJson(body), token);
        String sha = node == null ? null : node.path("id").asText(null);
        if (sha == null || sha.isBlank()) {
            // 【红线】没有 commit id 就不是一次成功的提交。
            //
            // 这里必须抛，不能返回 CommitResult(sha=null)：
            // 调用方 PlatformGenCoordinator 已有一层防线，但那是<b>调用方</b>的防线，
            // 任何其它调用方（或将来复用的新调用方）拿到 sha=null 都会当成提交成功，
            // 于是「上游拒绝提交」在页面上显示成「已推送」。
            //
            // 为什么落 502 而不是 400：请求本身可能完全合法，问题出在上游没给出可确认的结果，
            // 属于「网关/上游未能确认」，前端按网关错误态提示比按参数错误更准确。
            log.error("GitLab 提交未返回 commit id：{} 分支 {} 文件数 {}，响应 {}",
                    projectRef, branchName, safeFiles.size(), node);
            throw new BusinessException(502,
                    "代码提交未获确认：仓库未返回 commit id，本次提交不能视为成功。"
                            + "请到仓库确认该分支是否已有内容，再决定重试。");
        }
        return new CommitPublisher.CommitResult(sha, endpoint() + "/commit/" + sha, safeFiles.size());
    }

    /** 建 MR。 */
    public MrInfo createMergeRequest(String projectRef, String sourceBranch, String targetBranch,
                                     String title, String description, String token) {
        if (isMock()) {
            String iid = String.valueOf(mockMrSeq
                    .computeIfAbsent(projectRef, k -> new AtomicInteger(0)).incrementAndGet());
            String url = endpoint() + "/-/merge_requests/" + iid;
            mockMrs.put(mrKey(projectRef, iid), new MrInfo(true, iid, url, "opened"));
            mockMrDescriptions.put(mrKey(projectRef, iid), description);
            mockMrSources.put(mrKey(projectRef, iid), sourceBranch);
            record("createMergeRequest " + projectRef + " " + sourceBranch + "->" + targetBranch);
            return new MrInfo(true, iid, url, "opened");
        }
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("source_branch", sourceBranch);
        body.put("target_branch", targetBranch);
        body.put("title", title);
        body.put("description", description);
        JsonNode node = call("POST", base() + "/projects/" + enc(projectRef) + "/merge_requests",
                toJson(body), token);
        if (node == null) {
            return new MrInfo(false, null, null, null);
        }
        return new MrInfo(true, node.path("iid").asText(null), node.path("web_url").asText(null),
                node.path("state").asText(null));
    }

    /**
     * 更新 MR 描述（对齐 07 §8.1「MR 互带关联」第二次回填）。
     *
     * <p>全部仓库 MR 建成后，回填各 MR 描述中的「关联 MR 列表」；mock 模式仅记录描述快照。</p>
     */
    public MrInfo updateMergeRequestDescription(String projectRef, String mrIid, String description, String token) {
        if (mrIid == null || mrIid.isBlank()) {
            return new MrInfo(false, mrIid, null, null);
        }
        if (isMock()) {
            String key = mrKey(projectRef, mrIid);
            MrInfo existing = mockMrs.get(key);
            mockMrDescriptions.put(key, description);
            record("updateMergeRequestDescription " + projectRef + " " + mrIid);
            if (existing == null) {
                String url = endpoint() + "/-/merge_requests/" + mrIid;
                existing = new MrInfo(true, mrIid, url, "opened");
                mockMrs.put(key, existing);
            }
            return existing;
        }
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("description", description);
        JsonNode node = call("PUT", base() + "/projects/" + enc(projectRef) + "/merge_requests/"
                + enc(String.valueOf(mrIid)), toJson(body), token);
        if (node == null) {
            return new MrInfo(false, mrIid, null, null);
        }
        return new MrInfo(true, node.path("iid").asText(mrIid), node.path("web_url").asText(null),
                node.path("state").asText(null));
    }

    /** 查询分支。 */
    public BranchInfo getBranch(String projectRef, String branchName, String token) {
        if (isMock()) {
            Map<String, BranchInfo> branches = mockBranches.get(projectRef);
            BranchInfo info = branches == null ? null : branches.get(branchName);
            record("getBranch " + projectRef + " " + branchName);
            return info == null ? new BranchInfo(false, branchName, null) : info;
        }
        String url = base() + "/projects/" + enc(projectRef) + "/repository/branches/" + enc(branchName);
        JsonNode node = call("GET", url, null, token, 404);
        if (node == null) {
            return new BranchInfo(false, branchName, null);
        }
        return new BranchInfo(true, node.path("name").asText(branchName),
                node.path("commit").path("id").asText(null));
    }

    /**
     * 查询 MR（含 {@code state}：opened / merged / closed），用于「未认领却已合并」绕过检测（07 §18.8.2）。
     */
    public MrInfo getMergeRequest(String projectRef, String mrIid, String token) {
        if (mrIid == null || mrIid.isBlank()) {
            return new MrInfo(false, mrIid, null, null);
        }
        if (isMock()) {
            record("getMergeRequest " + projectRef + " " + mrIid);
            MrInfo info = mockMrs.get(mrKey(projectRef, mrIid));
            return info == null ? new MrInfo(false, mrIid, null, "unknown") : info;
        }
        String url = base() + "/projects/" + enc(projectRef) + "/merge_requests/" + enc(String.valueOf(mrIid));
        JsonNode node = call("GET", url, null, token, 404);
        if (node == null) {
            return new MrInfo(false, mrIid, null, "unknown");
        }
        return new MrInfo(true, node.path("iid").asText(mrIid), node.path("web_url").asText(null),
                node.path("state").asText(null));
    }

    /**
     * 按<b>源分支</b>查该分支上是否已有 open 的 MR（恢复任务补建 MR 前的查重）。
     *
     * <p><b>为什么补建 MR 之前必须真去查一次</b>：建 MR 在 HTTP 层面不是幂等的——同分支同 base
     * 再调一次，上游要么拒（重复 MR），要么在允许的分支上有自己的策略。更糟的是「上次其实建成功了，
     * 只是没等到响应」，此时不查就建会造出<b>第二个 MR</b>：同一个需求出现两条评审线，
     * 认领的人不知道哪条算数。所以恢复路径的顺序永远是「先查，查到就认领那个 iid；查不到才建」。</p>
     *
     * <p>只认 {@code state=opened}：merged / closed 的 MR 不能算「已经有了」，
     * 那段代码仍然没有人评审。查不到返回 {@code exists=false}。</p>
     */
    public MrInfo findOpenMergeRequestByBranch(String projectRef, String sourceBranch, String token) {
        if (sourceBranch == null || sourceBranch.isBlank()) {
            return new MrInfo(false, null, null, "unknown");
        }
        if (isMock()) {
            record("findOpenMergeRequestByBranch " + projectRef + " " + sourceBranch);
            for (Map.Entry<String, MrInfo> e : mockMrs.entrySet()) {
                if (!sourceBranch.equals(mockMrSources.get(e.getKey()))) {
                    continue;
                }
                MrInfo info = e.getValue();
                if (info != null && info.exists() && "opened".equalsIgnoreCase(info.state())) {
                    return info;
                }
            }
            return new MrInfo(false, null, null, "unknown");
        }
        String url = base() + "/projects/" + enc(projectRef) + "/merge_requests"
                + "?source_branch=" + enc(sourceBranch) + "&state=opened";
        JsonNode node = call("GET", url, null, token, 404);
        if (node == null || !node.isArray() || node.isEmpty()) {
            return new MrInfo(false, null, null, "unknown");
        }
        JsonNode first = node.get(0);
        return new MrInfo(true, first.path("iid").asText(null), first.path("web_url").asText(null),
                first.path("state").asText(null));
    }

    /**
     * 读取<b>某个 ref 上某个文件的完整内容</b>（恢复任务核对内容哈希用）。
     *
     * <p><b>为什么必须另加这个能力</b>：{@link #getCommit} 的 {@code changedFiles} 只有路径，
     * {@code diff} 语义也不是完整文件（大文件会截断、二进制走不通）。设计文档 §7 第 4 条
     * 把「回查接口能否提供足够信息」列为未验证项，结论就是<b>不能</b>——只凭 commit 元数据
     * 认不出「这次提交是不是我那次」，而认不出就只能重投，重投会造出第二个 commit。
     * 所以恢复路径改为逐文件取内容、自己算哈希。</p>
     *
     * @param ref 分支名 / commit sha / tag
     * @return 文件内容；文件在该 ref 上不存在时返回 {@code null}（与「调用失败」区分开）
     */
    public String getFileContent(String projectRef, String filePath, String ref, String token) {
        if (isMock()) {
            Map<String, String> files = mockBranchFiles.get(branchKey(projectRef, ref));
            record("getFileContent " + projectRef + " " + ref + " " + filePath);
            return files == null ? null : files.get(filePath);
        }
        String url = base() + "/projects/" + enc(projectRef) + "/repository/files/" + enc(filePath)
                + "/raw?ref=" + enc(ref);
        try (Response resp = exec("GET", url, null, token)) {
            if (resp.code() == 404) {
                return null;
            }
            if (!resp.isSuccessful() || resp.body() == null) {
                throw upstreamFailure("GET", url, resp.code(), resp.body() == null ? "" : resp.body().string());
            }
            return resp.body().string();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("GitLab 读取文件内容异常 {} {}@{}", projectRef, filePath, ref, e);
            throw new BusinessException(503, "GitLab 读取文件内容失败：" + e.getMessage());
        }
    }

    /**
     * 查询 commit（含 author/committer/parents 与<b>变更文件清单</b>）。
     *
     * <p><b>变更文件为什么必须另调 /diff 端点（v1.3 实机缺陷）</b>：GitLab 的
     * {@code GET /projects/:id/repository/commits/:sha} <b>不返回 {@code diff} 数组</b>
     * （只有 {@code stats}/{@code parent_ids} 等）；逐文件 diff 在
     * {@code GET .../commits/:sha/diff}。原实现读的是单 commit 响应里的 {@code diff}，
     * 于是 {@code changedFileCount} <b>恒为 0</b>：回查 {@code passed = … && changedCount > 0}
     * 恒 false → 因为 {@code passed=false}，author 一致性校验那段（{@code if (passed) {…}}）
     * 根本不执行 → {@code identityMatched} 恒 null → 模式B 回查<b>永远阻断</b>。
     * 实测：分支与 commit 都在、author 也读到了，界面却写「与基线无文件差异」。</p>
     *
     * <p><b>读不出来 ≠ 没有变更</b>：diff 端点失败（4xx/5xx/超时）时 {@code changedFileCount}
     * 返回 {@code null}（未知）并把原因放进 {@code diffError}，绝不退化成 0——0 是
     * 「查过了、确实没有差异」这个事实结论，用一次请求失败去伪造它，会把人引去查自己的分支。</p>
     *
     * <p>分页：GitLab 该端点默认每页 20 条，这里按 {@code per_page=100} 拉，并跟随
     * {@code X-Next-Page} 继续取；取不到 {@code X-Next-Page} 视为最后一页。</p>
     *
     * @param projectRef 项目路径或 id
     * @param sha        commit sha
     * @param token      读凭据（可空：公共项目匿名可读）
     */
    public CommitInfo getCommit(String projectRef, String sha, String token) {
        if (isMock()) {
            CommitInfo info = sha == null ? null : mockCommits.get(commitKey(projectRef, sha));
            record("getCommit " + projectRef + " " + sha);
            return info == null ? new CommitInfo(false, sha, null, null, null, null, null, 0, List.of()) : info;
        }
        String url = base() + "/projects/" + enc(projectRef) + "/repository/commits/" + enc(String.valueOf(sha));
        JsonNode node = call("GET", url, null, token, 404);
        if (node == null) {
            return new CommitInfo(false, sha, null, null, null, null, null, 0, List.of());
        }
        List<String> parents = new ArrayList<>();
        for (JsonNode p : node.path("parent_ids").isArray() ? node.path("parent_ids") : mapper.createArrayNode()) {
            parents.add(p.asText(""));
        }
        // 变更文件：单独打 /diff（单 commit 响应里没有 diff 数组，见方法 javadoc）
        String diffUrl = url + "/diff";
        List<String> changed = new ArrayList<>();
        Integer changedCount;
        String diffError = null;
        try {
            for (JsonNode d : callArrayPaged(diffUrl, token, DIFF_PAGE_SIZE)) {
                changed.add(diffPathOf(d));
            }
            changedCount = changed.size();
        } catch (RuntimeException e) {
            // 读不出来：留「未知」，不编 0
            changedCount = null;
            diffError = e.getMessage();
            changed.clear();
            // 只记路径与原因；token 与响应体里的敏感内容不在日志里出现
            log.warn("GitLab 读取 commit diff 失败（按未知处理，不当作 0）：{} {}", diffUrl, diffError);
        }
        return new CommitInfo(true, node.path("id").asText(sha),
                node.path("author_name").asText(null), node.path("author_email").asText(null),
                node.path("committer_name").asText(null), node.path("committer_email").asText(null),
                node.path("message").asText(null), changedCount, changed, parents, diffError);
    }

    /**
     * 两个 ref 之间的文件差异（{@code GET /projects/:id/repository/compare?from=&to=&straight=true}）。
     *
     * <p><b>为什么回查必须用它而不是单 commit 的 diff</b>：单 commit 的 diff 回答「这一个提交改了什么」，
     * 而放行要回答「这条分支相对基线有没有交付内容」。在默认分支上随便一个提交，前者非 0、后者为 0
     * ——拿前者当依据，就是「在 main 上回查也能通过」。</p>
     *
     * <p><b>分页</b>：compare 的 {@code diffs} 有上限，响应头同样给 {@code X-Next-Page}；
     * 按 {@code per_page=100} 翻到没有下一页为止（{@link #callCompareDiffs}）。</p>
     *
     * <p><b>失败不编 0</b>：任何读失败都返回 {@link CompareInfo#unknown}，由调用方判「不通过 + 原因」。
     * 把「读不出来」当成「没有差异」会把一次上游抖动变成一条确定的业务结论。</p>
     *
     * @param projectRef 项目路径或 id
     * @param from       基线 ref/sha
     * @param to         分支 head ref/sha
     * @param token      读凭据（可空：公共项目匿名可读）
     */
    public CompareInfo compare(String projectRef, String from, String to, String token) {
        if (isMock()) {
            record("compare " + projectRef + " " + from + "..." + to);
            String key = compareKey(projectRef, from, to);
            String injected = mockCompareErrors.get(key);
            if (injected != null) {
                return CompareInfo.unknown(from, to, injected);
            }
            CompareInfo seeded = mockCompares.get(key);
            if (seeded == null) {
                // **没播种 → 未知**，不默认成「无差异」：默认成 0 会让「忘了播种」的用例
                // 把「未知」测成「没有差异」，而这正是本次改动要区分开的两种结论。
                return CompareInfo.unknown(from, to,
                        "Mock 未播种该比较（" + from + "..." + to
                                + "）：请用 simulateMockCompare / simulateMockCompareFailure 显式给出结论");
            }
            // 祖先关系在这里被**强制**成 UNSUPPORTED：这是平台能力，不是数据。
            // GitLab 的 compare 响应里根本没有 status/ancestry，播种一个 DESCENDANT 只会测出一个假 E4。
            return seeded.withAncestry(AncestryState.UNSUPPORTED);
        }
        String url = base() + "/projects/" + enc(projectRef) + "/repository/compare"
                + "?from=" + enc(String.valueOf(from)) + "&to=" + enc(String.valueOf(to)) + "&straight=true";
        try {
            List<String> changed = new ArrayList<>();
            for (JsonNode d : callCompareDiffs(url, token, DIFF_PAGE_SIZE)) {
                changed.add(diffPathOf(d));
            }
            // UNSUPPORTED 而不是 UNKNOWN：GitLab 这个端点**不提供**祖先关系（响应只有
            // commits[] / diffs[] / compare_same_ref / compare_timeout）。这是「平台没有这项能力」，
            // 说成「这次没查到」会让用户反复重试一个永远不会成功的东西。
            return new CompareInfo(changed, null, from, to, AncestryState.UNSUPPORTED);
        } catch (RuntimeException e) {
            // 只记路径与原因；token 与响应体内容不进日志
            log.warn("GitLab compare 失败（按未知处理，不当作 0）：{} {}", url, e.getMessage());
            return CompareInfo.unknown(from, to, e.getMessage());
        }
    }

    /**
     * 分页拉 compare 的 {@code diffs}（响应是对象，不是数组，所以不能复用 {@link #callArrayPaged}）。
     *
     * @param url     端点（已带 from/to/straight，未带分页参数）
     * @param token   凭据
     * @param perPage 每页条数
     * @return 全部 diffs（保持上游顺序）
     */
    private List<JsonNode> callCompareDiffs(String url, String token, int perPage) {
        List<JsonNode> all = new ArrayList<>();
        int page = 1;
        int guard = 0;
        while (page > 0) {
            if (++guard > MAX_DIFF_PAGES) {
                log.warn("GitLab compare 分页超过上限 {} 页，停止翻页（{}）", MAX_DIFF_PAGES, url);
                break;
            }
            String pageUrl = url + "&per_page=" + perPage + "&page=" + page;
            try (Response resp = exec("GET", pageUrl, null, token)) {
                String body = resp.body() == null ? "" : resp.body().string();
                if (!resp.isSuccessful()) {
                    throw upstreamFailure("GET", pageUrl, resp.code(), body);
                }
                JsonNode node = body.isBlank() ? mapper.createObjectNode() : mapper.readTree(body);
                JsonNode diffs = node.path("diffs");
                if (diffs.isArray()) {
                    for (JsonNode d : diffs) {
                        all.add(d);
                    }
                }
                page = nextPageOf(resp, page);
            } catch (BusinessException e) {
                throw e;
            } catch (Exception e) {
                log.error("GitLab compare 分页调用异常 {}", pageUrl, e);
                throw new BusinessException(503, "GitLab compare 分页调用失败：" + e.getMessage());
            }
        }
        return all;
    }

    /** diff 里这一项的路径：优先 {@code new_path}（rename 时 {@code old_path} 是来源），空则回退。 */
    private String diffPathOf(JsonNode d) {
        String path = d.path("new_path").asText("");
        if (path.isBlank()) {
            path = d.path("old_path").asText("");
        }
        return path;
    }

    /**
     * 分页拉一个数组型端点（GitLab 用 {@code X-Next-Page} 声明下一页；<b>响应头</b>才是权威，
     * 不要靠「本页是否满 100 条」猜——那一页刚好多于/少于整数倍时会多打或少打一次）。
     *
     * @param url     端点（不带分页参数）
     * @param token   凭据
     * @param perPage 每页条数
     * @return 全部元素（保持上游顺序）
     */
    private List<JsonNode> callArrayPaged(String url, String token, int perPage) {
        List<JsonNode> all = new ArrayList<>();
        int page = 1;
        int guard = 0;
        while (page > 0) {
            if (++guard > MAX_DIFF_PAGES) {
                log.warn("GitLab 分页超过上限 {} 页，停止翻页（{}）", MAX_DIFF_PAGES, url);
                break;
            }
            String pageUrl = url + (url.contains("?") ? "&" : "?")
                    + "per_page=" + perPage + "&page=" + page;
            try (Response resp = exec("GET", pageUrl, null, token)) {
                String body = resp.body() == null ? "" : resp.body().string();
                if (!resp.isSuccessful()) {
                    throw upstreamFailure("GET", pageUrl, resp.code(), body);
                }
                JsonNode node = body.isBlank() ? mapper.createArrayNode() : mapper.readTree(body);
                if (!node.isArray()) {
                    throw new BusinessException(500, "GitLab 返回的 diff 不是数组：" + pathOf(pageUrl));
                }
                for (JsonNode item : node) {
                    all.add(item);
                }
                page = nextPageOf(resp, page);
            } catch (BusinessException e) {
                throw e;
            } catch (Exception e) {
                log.error("GitLab 分页调用异常 {}", pageUrl, e);
                throw new BusinessException(503, "GitLab 分页调用失败：" + e.getMessage());
            }
        }
        return all;
    }

    /** 解析 {@code X-Next-Page}：空/非法/不前进 → 0（结束）。 */
    private int nextPageOf(Response resp, int currentPage) {
        String next = resp.header("X-Next-Page");
        if (next == null || next.isBlank()) {
            return 0;
        }
        try {
            int parsed = Integer.parseInt(next.trim());
            // 不前进就停：防御上游把本页号又回给我们导致死循环
            return parsed > currentPage ? parsed : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 查询 MR approve 状态（CE 可用，但无 required approvals，仅作认领回查）。 */
    public ApprovalsInfo getMrApprovals(String projectRef, String mrIid, String token) {
        if (isMock()) {
            record("getMrApprovals " + projectRef + " " + mrIid);
            ApprovalsInfo info = mockMrApprovals.get(mrKey(projectRef, mrIid));
            // 默认未 approve（未模拟 approve 动作时）
            return info == null ? new ApprovalsInfo(false, "unapproved", List.of()) : info;
        }
        String url = base() + "/projects/" + enc(projectRef) + "/merge_requests/" + enc(String.valueOf(mrIid))
                + "/approvals";
        // MR 刚建好时 approvals 端点可能 404（CE 语义差异）：按「未知」处理，不当作调用失败。
        JsonNode node = call("GET", url, null, token, 404);
        if (node == null) {
            return new ApprovalsInfo(false, "unknown", List.of());
        }
        List<String> approvedBy = new ArrayList<>();
        for (JsonNode a : node.path("approved_by").isArray() ? node.path("approved_by") : mapper.createArrayNode()) {
            approvedBy.add(a.path("user").path("username").asText(null));
        }
        return new ApprovalsInfo(node.path("approved").asBoolean(false),
                node.path("state").asText(null), approvedBy);
    }

    // ---------- 能力：MR 评审意见（discussions，只读） ----------

    /**
     * 拉取某个 MR 的全部评审意见（{@code GET /projects/:id/merge_requests/:iid/discussions}）。
     *
     * <p><b>为什么是 discussions 而不是 notes</b>：GitLab 的 discussions 接口一次覆盖两类意见——
     * 带 {@code position} 的行内评论与 {@code individual_note} 的整体评论；只调 notes 会丢
     * {@code position}，于是"哪一行"这个第二段唯一的定位依据就没有了（PRD P0-3）。</p>
     *
     * <p><b>这是一个纯读能力</b>：本类中不存在任何向 MR 写 note / 建 discussion 的方法，
     * 平台对 GitLab 只做镜像（PRD §一 非目标；契约见 {@code MrReviewNoteNoWriteContractTest}）。</p>
     *
     * <p><b>分页三重终止</b>（见 {@link #callDiscussionPages}）：本页不满 per_page 即停 /
     * 本页为空即停 / 达 {@link #MAX_DISCUSSION_PAGES} 页 WARN 后停。
     * <b>不能复用 {@code callArrayPaged}</b>：那个方法完全靠 {@code X-Next-Page} 页头判断下一页，
     * 而 mock 模式不过 HTTP、拿不到页头，只会请求 1 次——AC20 的"250 条 → 3 次请求"
     * 会静默退化成"只拉了 100 条"，且没有任何报错。</p>
     *
     * <p><b>容错（U1 未实测的兜底）</b>：单条 note 解析失败只丢该条 + WARN，整批不抛；
     * {@code system=true} 的系统消息（"added 1 commit"）计入 {@code skippedSystem} 不进结果；
     * {@code position} 缺失或为空对象一律降级为整体评论，<b>不丢弃</b>。</p>
     *
     * @param projectRef 项目 id 或 path
     * @param mrIid      MR iid（空 → 直接返回空结果，不发请求）
     * @param token      读凭据
     */
    public DiscussionsResult getMergeRequestDiscussions(String projectRef, String mrIid, String token) {
        if (mrIid == null || mrIid.isBlank()) {
            return new DiscussionsResult(List.of(), 0, 0, 0);
        }
        if (isMock()) {
            record("getMergeRequestDiscussions " + projectRef + " " + mrIid);
            String key = discussionKey(projectRef, mrIid);
            String injected = mockDiscussionErrors.get(key);
            if (injected != null) {
                // 抛错而不是返回空列表：空列表在页面上会被读成"这条 MR 上没有意见"，
                // 而真相是"我们没取到"。AC11 的"失败不写半截"也依赖它真的抛。
                throw new BusinessException(502, injected);
            }
            // 切片模拟分页：让循环与三重终止条件在 mock 下被真实执行一遍，
            // 否则"翻页"这段代码在 CI 里永远是没跑过的死代码。
            return callDiscussionPages("mock:" + key, DISCUSSION_PAGE_SIZE,
                    (page, perPage) -> mockDiscussionPage(key, page, perPage));
        }
        String url = base() + "/projects/" + enc(projectRef) + "/merge_requests/"
                + enc(String.valueOf(mrIid)) + "/discussions";
        return callDiscussionPages(pathOf(url), DISCUSSION_PAGE_SIZE,
                (page, perPage) -> fetchDiscussionPage(url, token, page, perPage));
    }

    /** 一页的取数方式：真实模式走 HTTP，mock 模式走内存切片。两者共用同一段翻页与解析。 */
    @FunctionalInterface
    private interface DiscussionPageFetcher {
        List<JsonNode> fetch(int page, int perPage);
    }

    /**
     * 分页拉 discussions 并解析（三重终止条件，缺一不可）。
     *
     * <ol>
     *   <li><b>本页条数 &lt; perPage → 停</b>：250 条按 100/页 切成 100/100/50，第 3 次拿到 50 即停
     *       （AC20 的"共请求 3 次"就是按这条算的）。</li>
     *   <li><b>本页为空 → 停</b>：上游按页头翻到尽头时会返回空数组，不必再多打一次。</li>
     *   <li><b>页数达 {@link #MAX_DISCUSSION_PAGES} → WARN + 停</b>：防上游忽略 per_page 永远返满页。</li>
     * </ol>
     *
     * <p>不加 {@code X-Next-Page} 判断：这个方法的契约是"按 per_page 切片"，mock 与真实都能满足；
     * 若同时看页头，mock 模式下页头为空会让第 1 页就停，反而破坏 AC20 的一致性。</p>
     */
    private DiscussionsResult callDiscussionPages(String label, int perPage, DiscussionPageFetcher fetcher) {
        List<DiscussionNote> notes = new ArrayList<>();
        ParseTally tally = new ParseTally();
        int page = 1;
        int pagesFetched = 0;
        while (true) {
            if (pagesFetched >= MAX_DISCUSSION_PAGES) {
                log.warn("GitLab discussions 分页达到上限 {} 页，停止翻页（{}）：已取 {} 条，可能仍有未取到的意见",
                        MAX_DISCUSSION_PAGES, label, notes.size());
                break;
            }
            List<JsonNode> discussions = fetcher.fetch(page, perPage);
            pagesFetched++;
            if (discussions == null || discussions.isEmpty()) {
                break;
            }
            for (JsonNode discussion : discussions) {
                parseDiscussion(discussion, notes, tally);
            }
            if (discussions.size() < perPage) {
                break;
            }
            page++;
        }
        return new DiscussionsResult(List.copyOf(notes), tally.skippedSystem, tally.failed, pagesFetched);
    }

    /** 取一页 discussions（真实 HTTP）。非 2xx 一律抛：静默返回空页会把"没取到"写成"没有意见"。 */
    private List<JsonNode> fetchDiscussionPage(String url, String token, int page, int perPage) {
        String pageUrl = url + "?per_page=" + perPage + "&page=" + page;
        try (Response resp = exec("GET", pageUrl, null, token)) {
            String body = resp.body() == null ? "" : resp.body().string();
            if (!resp.isSuccessful()) {
                throw upstreamFailure("GET", pageUrl, resp.code(), body);
            }
            JsonNode node = body.isBlank() ? mapper.createArrayNode() : mapper.readTree(body);
            if (!node.isArray()) {
                throw new BusinessException(500, "GitLab 返回的 discussions 不是数组：" + pathOf(pageUrl));
            }
            List<JsonNode> list = new ArrayList<>();
            for (JsonNode d : node) {
                list.add(d);
            }
            return list;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("GitLab discussions 分页调用异常 {}", pageUrl, e);
            throw new BusinessException(503, "GitLab discussions 分页调用失败：" + e.getMessage());
        }
    }

    /** mock 下按 per_page 切片（与上游的切片语义一致，才能让"本页不满即停"真的被触发）。 */
    private List<JsonNode> mockDiscussionPage(String key, int page, int perPage) {
        List<JsonNode> all = mockDiscussions.getOrDefault(key, List.of());
        int from = (page - 1) * perPage;
        if (from < 0 || from >= all.size()) {
            return List.of();
        }
        return new ArrayList<>(all.subList(from, Math.min(from + perPage, all.size())));
    }

    /**
     * 解析一条 discussion（内含 1..N 条 note），<b>单条失败不拖垮整批</b>。
     *
     * <p>WARN 里只记 discussion id 与原因，<b>不记 body</b>：意见正文是客户的代码评审内容，
     * 落进平台日志等于把审计证据复制到日志系统，而日志的访问面比库大得多。</p>
     */
    private void parseDiscussion(JsonNode discussion, List<DiscussionNote> out, ParseTally tally) {
        String discussionId = textOf(discussion, "id");
        JsonNode notes = discussion.path("notes");
        if (!notes.isArray()) {
            tally.failed++;
            log.warn("GitLab discussion 结构异常（缺 notes 数组），跳过整个讨论：discussion={}", discussionId);
            return;
        }
        for (JsonNode note : notes) {
            try {
                if (note.path("system").asBoolean(false)) {
                    // 系统消息（added 1 commit / changed the description）不是人写的意见，
                    // 留存会淹没列表（AC4）。计入单独计数，不落库也不报错。
                    tally.skippedSystem++;
                    continue;
                }
                if (!note.hasNonNull("id")) {
                    throw new IllegalArgumentException("缺 note.id");
                }
                long noteId = note.path("id").asLong();
                String author = noteAuthor(note);
                if (author == null) {
                    throw new IllegalArgumentException("缺 author.username");
                }
                String body = noteBody(note);
                if (body.isBlank()) {
                    // 与 webhook 分支同一个口径：缺正文 = 这一条不可用（MALFORMED / failed），
                    // 而不是"落一条空正文"。空正文在页面上看起来只是"这条意见写得短"，
                    // 实际上审计证据已经丢了——两条路给出不同结论更糟。
                    throw new IllegalArgumentException("缺正文（body / note 两个字段都没有内容）");
                }
                Instant createdAt = parseGitLabTime(textOf(note, "created_at"));
                if (createdAt == null) {
                    throw new IllegalArgumentException("created_at 缺失或不可解析");
                }
                Instant updatedAt = parseGitLabTime(textOf(note, "updated_at"));
                if (updatedAt == null) {
                    updatedAt = createdAt;
                }
                boolean resolvable = note.path("resolvable").asBoolean(false);
                // "不适用"不是 false：GitLab 没给可解决语义（整体评论）时留 null（PRD U2）。
                Boolean resolved = resolvable ? Boolean.valueOf(note.path("resolved").asBoolean(false)) : null;
                String noteType = MrReviewNote.TYPE_OVERALL;
                String filePath = null;
                Integer lineNumber = null;
                JsonNode position = note.path("position");
                String newPath = position.path("new_path").asText("");
                String oldPath = position.path("old_path").asText("");
                if (!newPath.isBlank() || !oldPath.isBlank()) {
                    noteType = MrReviewNote.TYPE_DIFF;
                    filePath = !newPath.isBlank() ? newPath : oldPath;
                    lineNumber = lineOf(position);
                }
                out.add(new DiscussionNote(noteId, discussionId, noteType, filePath, lineNumber, author,
                        body, resolved, createdAt, updatedAt));
            } catch (RuntimeException e) {
                tally.failed++;
                log.warn("GitLab discussion note 解析失败（跳过该条，其余照常）：discussion={} 原因={}",
                        discussionId, e.getMessage());
            }
        }
    }

    /** 行号：{@code new_line} → 空则 {@code old_line} → 都空则 null（删除行的意见只有 old_line）。 */
    private static Integer lineOf(JsonNode position) {
        if (position.hasNonNull("new_line")) {
            return position.path("new_line").asInt();
        }
        if (position.hasNonNull("old_line")) {
            return position.path("old_line").asInt();
        }
        return null;
    }

    /** note 的作者名：discussions 接口用 {@code author.username}，个别版本/形状给 {@code user.username}。 */
    private static String noteAuthor(JsonNode note) {
        String author = note.path("author").path("username").asText("");
        if (!author.isBlank()) {
            return author;
        }
        String user = note.path("user").path("username").asText("");
        return user.isBlank() ? null : user;
    }

    /**
     * 意见正文：webhook 事件字段名是 {@code note}，REST 的 discussions 接口是 {@code body}。
     *
     * <p><b>两个都读，顺序 {@code note} → {@code body}</b>，与 webhook 分支逐字同一套规则：
     * 同一条意见从两条路进来必须得到同一个结论。只认一个的话，换一端（webhook ↔ 手工同步）
     * 同一批意见就会有一半落成空正文——而正文是审计证据，空字符串在页面上看起来只是
     * "这条意见写得短"。</p>
     *
     * <p><b>两个都没有 → 按解析失败处理（{@code failed++}）</b>，与 webhook 侧
     * 「缺正文 → MALFORMED」同一口径。曾有一版这里是"落一条空正文"，
     * 于是同一条 note 从 webhook 进来被丢掉、从手工同步进来却留下一行空壳——两条路两个结论。</p>
     */
    private static String noteBody(JsonNode note) {
        String text = note.path("note").asText("");
        if (!text.isBlank()) {
            return text;
        }
        return note.path("body").asText("");
    }

    private static String textOf(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isValueNode() && !v.isNull() ? v.asText() : null;
    }

    /**
     * 解析 GitLab 的时间字面量（<b>只认事实，认不出就返回 null，绝不猜 now</b>）。
     *
     * <p>为什么必须容忍多种形状：webhook payload 给的是 {@code "2024-01-02 03:04:05 UTC"}，
     * REST 接口给的是 ISO-8601（{@code 2024-01-02T03:04:05.123Z}），个别版本还带
     * {@code +08:00} 偏移。只认一种就会把一半事件判成"时间不可解析"，
     * 而时间列是 NOT NULL——那等于整个功能在客户环境里一条都收不进来。
     * 返回 null 由调用方决定是"整条丢弃 + WARN"（解析侧）还是"补一个缺省"（落库侧）。</p>
     */
    public static Instant parseGitLabTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        try {
            return Instant.parse(value);
        } catch (RuntimeException ignored) {
            // 继续尝试其它形状
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (RuntimeException ignored) {
            // 继续尝试其它形状
        }
        for (String pattern : TIME_PATTERNS) {
            try {
                return LocalDateTime.parse(value, DateTimeFormatter.ofPattern(pattern))
                        .toInstant(ZoneOffset.UTC);
            } catch (RuntimeException ignored) {
                // 继续尝试下一个形状
            }
        }
        return null;
    }

    /** {@link #parseGitLabTime} 支持的"无偏移"字面量形状（按出现概率排序）。 */
    private static final List<String> TIME_PATTERNS = List.of(
            "yyyy-MM-dd HH:mm:ss 'UTC'",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm:ss");

    /** 解析计数（解析是"逐条跳过、整批不抛"，计数器必须是可累加的外部状态）。 */
    private static final class ParseTally {
        private int skippedSystem;
        private int failed;
    }

    /** 获取仓库归档（tarball/zip）。Mock 模式返回内置样例源码树归档。 */
    public byte[] getProjectArchive(String projectRef, String ref, String format, String token) {
        if (isMock()) {
            record("getProjectArchive " + projectRef + " ref=" + ref);
            String key = archiveKey(projectRef, ref);
            String injected = mockArchiveErrors.get(key);
            if (injected != null) {
                // 模拟「上游读不回来」：抛错而不是返回空归档。
                // 返回空归档会让上层把它读成「树里确实没有这个文件」——把没读到变成没有。
                throw new BusinessException(502, injected);
            }
            byte[] seeded = mockArchives.get(key);
            return seeded != null ? seeded : mockArchiveZip();
        }
        String f = (format == null || format.isBlank()) ? "zip" : format;
        String url = base() + "/projects/" + enc(projectRef) + "/repository/archive." + f
                + "?sha=" + enc(ref == null ? "HEAD" : ref);
        return callBytes(url, token);
    }

    // ---------- 能力：GitLab 用户 / 邮箱映射（对齐 §16.3.7 R3，凭据校验） ----------

    /** 校验凭据有效（调 {@code GET /user}）；Mock 模式：token 非空即视为有效。 */
    public UserInfo whoAmI(String token) {
        if (isMock()) {
            record("whoAmI");
            boolean valid = token != null && !token.isBlank();
            return new UserInfo(valid, valid ? "mock-user" : null);
        }
        // 401/403 是「凭据无效」这个业务结果本身，不能变成异常把校验流程打挂。
        JsonNode node = call("GET", base() + "/user", null, token, 401, 403);
        if (node == null) {
            return new UserInfo(false, null);
        }
        return new UserInfo(true, node.path("username").asText(null));
    }

    /**
     * 邮箱是否已注册为 GitLab 用户（调 {@code GET /users?search={email}}）。
     *
     * <p>Mock 模式：命中 {@code app.gitlab.mock-unregistered-emails} 视为未注册，其余视为已注册
     * （对齐 §16.3.7 R3）。</p>
     */
    public boolean isEmailRegistered(String email, String token) {
        if (email == null || email.isBlank()) {
            return false;
        }
        String e = email.trim().toLowerCase(java.util.Locale.ROOT);
        if (isMock()) {
            record("searchUsers " + e);
            return !gitLabConfig.mockUnregisteredList().contains(e);
        }
        String url = base() + "/users?search=" + enc(e);
        JsonNode node = call("GET", url, null, token, 404);
        return node != null && node.isArray() && node.size() > 0;
    }

    // ---------- Mock 测试钩子（仅在 mock 模式下有意义） ----------

    /** 模拟"用户已 push"——登记分支头。 */
    public void simulateMockBranch(String projectRef, String branchName, String headCommit) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        mockBranches.computeIfAbsent(projectRef, k -> new ConcurrentHashMap<>())
                .put(branchName, new BranchInfo(true, branchName, headCommit));
    }

    /** 模拟 push 产生的 commit（含 author/committer 与变更文件）。 */
    public void simulateMockCommit(String projectRef, String sha, String branchName,
                                   String authorName, String authorEmail,
                                   String committerName, String committerEmail,
                                   String message, List<String> changedFiles) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        List<String> changed = changedFiles == null ? List.of() : changedFiles;
        mockCommits.put(commitKey(projectRef, sha), new CommitInfo(true, sha, authorName, authorEmail,
                committerName, committerEmail, message, changed.size(), changed));
        if (branchName != null) {
            mockBranches.computeIfAbsent(projectRef, k -> new ConcurrentHashMap<>())
                    .put(branchName, new BranchInfo(true, branchName, sha));
        }
    }

    /**
     * 模拟牵头人在 GitLab 对 MR 执行 approve（mock 模式专用）。
     *
     * @param approvers approve 人账号列表（归属核对用，通常为牵头人 gitAccountRef / 用户名）
     */
    /**
     * Mock：登记一次「base → head 有这些文件差异」的比较结果（回查的基线判定用）。
     *
     * @param projectRef   项目
     * @param from         基线 sha/ref
     * @param to           分支 head sha
     * @param changedFiles 差异文件路径（空列表 = 确实没有差异）
     */
    public void simulateMockCompare(String projectRef, String from, String to, List<String> changedFiles) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        List<String> changed = changedFiles == null ? List.of() : changedFiles;
        mockCompares.put(compareKey(projectRef, from, to),
                new CompareInfo(changed, null, from, to));
    }

    /**
     * Mock：让某次 compare 读失败（模拟上游 500）。
     *
     * <p>用它才能验证「未知 ≠ 没有差异」：失败必须落成「不通过 + 无法读取」，不许变成 0 差异。</p>
     *
     * @param projectRef 项目
     * @param from       基线 sha/ref
     * @param to         分支 head sha
     * @param error      失败原因（会进 reason）
     */
    public void simulateMockCompareFailure(String projectRef, String from, String to, String error) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        mockCompareErrors.put(compareKey(projectRef, from, to),
                error == null || error.isBlank() ? "模拟 compare 失败" : error);
    }

    /**
     * Mock：播种某次归档读取的结果（E3 的代码树对账，V40）。
     *
     * <p>用真实 zip 字节而不是「路径 → 内容」的表：对账要走完整的解包 + sha256 路径，
     * 中间少一层真实数据，测出来的「通过」就不算通过。</p>
     *
     * @param projectRef 项目
     * @param ref        ref/sha
     * @param archive    zip 字节
     */
    public void simulateMockArchive(String projectRef, String ref, byte[] archive) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        mockArchives.put(archiveKey(projectRef, ref), archive);
    }

    /**
     * Mock：让某次归档读取失败（模拟上游 500 / 网络异常）。
     *
     * <p>用它才能验证「未取得 ≠ 不存在」：读失败必须落成 {@code READ_FAILED}，
     * 而不是「树里没有这个文件」。</p>
     *
     * @param projectRef 项目
     * @param ref        ref/sha
     * @param error      失败原因（会进说明）
     */
    public void simulateMockArchiveFailure(String projectRef, String ref, String error) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        mockArchiveErrors.put(archiveKey(projectRef, ref),
                error == null || error.isBlank() ? "模拟归档读取失败" : error);
    }

    /** 归档 mock 的键（项目 + ref）。 */
    private static String archiveKey(String projectRef, String ref) {
        return projectRef + "@" + (ref == null ? "" : ref);
    }

    public void simulateMockMrApprove(String projectRef, String mrIid, List<String> approvers) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        List<String> safe = approvers == null ? List.of() : List.copyOf(approvers);
        mockMrApprovals.put(mrKey(projectRef, mrIid), new ApprovalsInfo(true, "approved", safe));
        record("simulateMrApprove " + projectRef + " " + mrIid);
    }

    /** 模拟取消 approve（mock 模式专用）。 */
    public void simulateMockMrUnapprove(String projectRef, String mrIid) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        mockMrApprovals.put(mrKey(projectRef, mrIid), new ApprovalsInfo(false, "unapproved", List.of()));
        record("simulateMrUnapprove " + projectRef + " " + mrIid);
    }

    /** 模拟 MR 已被合并（mock 模式专用，供「绕过平台」巡检检测）。 */
    public void simulateMockMrMerged(String projectRef, String mrIid) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        String url = endpoint() + "/-/merge_requests/" + mrIid;
        mockMrs.put(mrKey(projectRef, mrIid), new MrInfo(true, mrIid, url, "merged"));
        record("simulateMrMerged " + projectRef + " " + mrIid);
    }

    /**
     * Mock：播种某 MR 的 discussions（<b>原始 JSON</b>，不是解析好的结果）。
     *
     * <p>为什么播 raw JSON：让 mock 与真实模式<b>共用同一段解析代码</b>。若直接播种
     * {@link DiscussionNote}，解析逻辑在 mock 下永远不执行，字段读错也能全绿——
     * 这个仓已经在 {@code getCommit} 上栽过一次（单 commit 响应里没有 {@code diff}，
     * mock 里怎么塞代码就怎么读，两边一起错，直到实机才暴露）。</p>
     *
     * <p>播种数量决定分页次数：250 条 + per_page=100 → 100/100/50 共 3 次请求（AC20）。
     * 超过 {@link #MAX_DISCUSSION_PAGES} 页的部分不会被取到（护栏生效，与真实模式一致）。</p>
     *
     * @param projectRef   项目
     * @param mrIid        MR iid
     * @param discussions  原始 discussion 数组（每个元素形如 {@code {"id":..,"notes":[..]}}）
     */
    public void simulateMockDiscussions(String projectRef, String mrIid, List<JsonNode> discussions) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        mockDiscussions.put(discussionKey(projectRef, mrIid),
                discussions == null ? List.of() : List.copyOf(discussions));
    }

    /**
     * Mock：让某 MR 的 discussions 读取失败（模拟上游 500 / 超时）。
     *
     * <p>用它验证 AC11：失败必须<b>抛</b>，不能落成空列表——空列表会让页面显示
     * "这条 MR 上暂时没有评审意见"，而真相是没取到。</p>
     */
    public void simulateMockDiscussionsFailure(String projectRef, String mrIid, String error) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        mockDiscussionErrors.put(discussionKey(projectRef, mrIid),
                error == null || error.isBlank() ? "模拟 discussions 读取失败" : error);
    }

    /** discussions mock 的键（项目 + MR iid）。 */
    private static String discussionKey(String projectRef, String mrIid) {
        return projectRef + "#" + mrIid;
    }

    /** 调用记录快照（Mock 模式断言用）。 */
    public List<String> callLog() {
        synchronized (callLog) {
            return new ArrayList<>(callLog);
        }
    }

    /** MR 描述快照（Mock 模式断言「MR 互带回填」用；非 mock 返回 null）。 */
    public String mockMrDescription(String projectRef, String mrIid) {
        if (!isMock()) {
            return null;
        }
        return mockMrDescriptions.get(mrKey(projectRef, mrIid));
    }

    /** 清空 Mock 状态。 */
    public void resetMock() {
        mockBranches.clear();
        mockCommits.clear();
        mockBranchFiles.clear();
        mockMrs.clear();
        mockMrDescriptions.clear();
        mockMrSources.clear();
        mockMrApprovals.clear();
        mockMrSeq.clear();
        mockDiscussions.clear();
        mockDiscussionErrors.clear();
        synchronized (callLog) {
            callLog.clear();
        }
    }

    // ---------- 内部：HTTP ----------

    /**
     * 是否为<b>服务账号 Token</b>（== 配置的默认 Token）。用于 Mock 如实判定 committer：
     * 服务账号 Token 提交 → committer 记为服务账号（对齐真实 GitLab「committer = 调用账号」）。
     */
    private boolean isServiceAccountToken(String token) {
        String sa = gitLabConfig.getToken();
        return token != null && !token.isBlank() && sa != null && !sa.isBlank() && token.equals(sa);
    }

    private String endpoint() {
        String e = gitLabConfig.getEndpoint();
        return (e == null || e.isBlank()) ? "http://gitlab.intra" : trimTrailingSlash(e);
    }

    private String base() {
        return endpoint() + "/api/v4";
    }

    /**
     * 执行一次 GitLab REST 调用；<b>非 2xx 默认抛 {@link BusinessException}</b>。
     *
     * <p><b>为什么默认抛（v1.2 实机缺陷）</b>：本方法此前对所有非 2xx 只 {@code log.warn} 后
     * {@code return null}。这使 {@link #commitFiles} 在提交被上游拒绝时返回 {@code sha = null} 的
     * 「成功」结果，调用方 {@code PlatformGenCoordinator} 照样把任务置为「已推送分支」——
     * 用户看到绿色成功提示，仓库里却什么都没有。上游的拒绝原因只留在服务端日志里，页面上完全看不见。</p>
     *
     * <p><b>为什么用可变参数而不是另起一个方法</b>：读路径里「404 = 查无此项」是<b>正常业务结果</b>
     * （查分支、查 commit、查 MR 都依赖它），不能因为改了写路径就把它一起变成异常；而
     * {@code whoAmI} 更是要用 401 表达「凭据无效」。所以把「哪些状态码可以被容忍」交给调用点声明，
     * 容忍的状态码返回 {@code null}（与改动前的语义一致），其余一律抛错。</p>
     *
     * @param toleratedStatuses 可容忍的上游状态码；命中时返回 {@code null} 由调用方解释为「查无此项」
     */
    private JsonNode call(String method, String url, String json, String token, int... toleratedStatuses) {
        try (Response resp = exec(method, url, json, token)) {
            String body = resp.body() == null ? "" : resp.body().string();
            if (!resp.isSuccessful()) {
                for (int tolerated : toleratedStatuses) {
                    if (resp.code() == tolerated) {
                        log.debug("GitLab 调用命中可容忍状态码 {} {} → {}", method, url, tolerated);
                        return null;
                    }
                }
                throw upstreamFailure(method, url, resp.code(), body);
            }
            return body.isBlank() ? mapper.createObjectNode() : mapper.readTree(body);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("GitLab 调用异常 {} {}", method, url, e);
            throw new BusinessException(503, "GitLab 调用失败：" + e.getMessage());
        }
    }

    /**
     * 把上游失败翻译成异常：文案带方法、端点、状态码与响应体前 500 字符。
     *
     * <p>完整响应体只截断不留弃——上游 GitLab 的 400 响应体通常就是唯一能说明原因的东西
     * （例如「A file with this name already exists」），截掉等于让人重跑一遍还看不到原因。</p>
     */
    private BusinessException upstreamFailure(String method, String url, int status, String body) {
        String detail = body == null ? "" : body.replaceAll("\\s+", " ").trim();
        if (detail.length() > 500) {
            detail = detail.substring(0, 500) + "…";
        }
        String message = "GitLab 调用失败：" + method + " " + pathOf(url) + " → 上游返回 " + status
                + (detail.isEmpty() ? "" : "，" + detail);
        // 上游 5xx / 429 / 限流是「服务不可用」，不能让用户去改请求参数；上游 4xx 才是可自行纠正的输入问题。
        int code = (status >= 500 || status == 429) ? 503 : 400;
        log.warn("GitLab 调用失败 {} {} → {} {}", method, url, status, detail);
        // 带上原始状态码：调用方（如回查链路）必须能区分 401/403（凭据无权）与 404（真的没有），
        // 否则「没权限看」会被写成「分支不存在」。
        return new UpstreamHttpException(code, status, message);
    }

    /** 取 URL 的 path 部分（去主机与查询串），写进异常文案时避免暴露内网主机名。 */
    private String pathOf(String url) {
        HttpUrl parsed = HttpUrl.parse(url);
        return parsed == null ? url : parsed.encodedPath();
    }

    private byte[] callBytes(String url, String token) {
        try (Response resp = exec("GET", url, null, token)) {
            if (!resp.isSuccessful() || resp.body() == null) {
                throw BusinessException.notFound("仓库归档获取失败：" + url);
            }
            return resp.body().bytes();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("GitLab 归档获取异常 {}", url, e);
            throw new BusinessException(500, "GitLab 归档获取失败：" + e.getMessage());
        }
    }

    private Response exec(String method, String url, String json, String token) {
        HttpUrl parsed = Objects.requireNonNull(HttpUrl.parse(url), "非法 GitLab URL");
        Request.Builder rb = new Request.Builder().url(parsed);
        if (token != null && !token.isBlank()) {
            rb.header("PRIVATE-TOKEN", token);
        }
        RequestBody body = json == null ? null : RequestBody.create(json, JSON);
        if ("POST".equals(method)) {
            rb.post(body == null ? RequestBody.create("", JSON) : body);
        } else if ("PUT".equals(method)) {
            rb.put(body == null ? RequestBody.create("", JSON) : body);
        } else {
            rb.get();
        }
        try {
            return http().newCall(rb.build()).execute();
        } catch (Exception e) {
            throw new BusinessException(500, "GitLab 网络调用失败：" + e.getMessage());
        }
    }

    private OkHttpClient http() {
        OkHttpClient c = httpClient;
        if (c == null) {
            synchronized (this) {
                c = httpClient;
                if (c == null) {
                    int timeout = gitLabConfig.getTimeoutSeconds() > 0 ? gitLabConfig.getTimeoutSeconds() : 30;
                    c = new OkHttpClient.Builder()
                            .connectTimeout(Duration.ofSeconds(timeout))
                            .readTimeout(Duration.ofSeconds(timeout))
                            .writeTimeout(Duration.ofSeconds(timeout))
                            .build();
                    httpClient = c;
                }
            }
        }
        return c;
    }

    private String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }

    private String trimTrailingSlash(String s) {
        String r = s.trim();
        while (r.endsWith("/")) {
            r = r.substring(0, r.length() - 1);
        }
        return r;
    }

    private String toJson(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (Exception e) {
            throw new IllegalStateException("JSON 序列化失败: " + e.getMessage(), e);
        }
    }

    private void record(String entry) {
        synchronized (callLog) {
            callLog.add(entry);
        }
    }

    /** Mock compare 的键：项目 + from + to（三者共同定位一次比较）。 */
    private String compareKey(String projectRef, String from, String to) {
        return projectRef + "|" + from + "|" + to;
    }

    private String commitKey(String projectRef, String sha) {
        return projectRef + "@" + sha;
    }

    private String branchKey(String projectRef, String ref) {
        return projectRef + "|" + ref;
    }

    private String mrKey(String projectRef, String iid) {
        return projectRef + "#" + iid;
    }

    private String fullSha(String seed) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] bytes = md.digest(seed.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-1 计算失败: " + e.getMessage(), e);
        }
    }

    /** 内置样例源码树归档（mock 模式仓库记忆索引解包用）。 */
    private byte[] mockArchiveZip() {
        String[][] files = {
                {"src/main/java/com/bank/order/pay/PayService.java",
                        "package com.bank.order.pay;\n// 支付处理服务\npublic class PayService {\n}\n"},
                {"src/main/java/com/bank/order/pay/PayController.java",
                        "package com.bank.order.pay;\n// 支付接口\npublic class PayController {\n}\n"},
                {"src/main/java/com/bank/order/settle/SettleService.java",
                        "package com.bank.order.settle;\n// 结算服务\npublic class SettleService {\n}\n"},
                {"src/main/resources/schema.sql",
                        "create table t_order (id bigint primary key);\n"},
                {"README.md", "# order-backend\n订单服务\n"}};
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (ZipOutputStream zos = new ZipOutputStream(bos)) {
                for (String[] f : files) {
                    zos.putNextEntry(new ZipEntry("archive/" + f[0]));
                    zos.write(f[1].getBytes(StandardCharsets.UTF_8));
                    zos.closeEntry();
                }
            }
            return bos.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("构造样例归档失败: " + e.getMessage(), e);
        }
    }

    // ---------- 返回模型 ----------

    /** 分支信息。 */
    public record BranchInfo(boolean exists, String name, String commitSha) {
    }

    /** commit 信息（含 author/committer，供模式B 身份校验与 diff 摘要）。 */
    /**
     * commit 回查结果。
     *
     * @param parents 父 commit sha 列表。本轮不参与放行判定，但必须解析出来：
     *                将来要证明「报告 commit 在代码 commit 之后」需要的是<b>拓扑关系</b>，
     *                而拓扑只能从 parents/compare 得到，从内容（archive）里看不出来。
     *                丢了这个字段，那条能力就得从头再补一次取数。
     * @param changedFileCount <b>变更文件数；{@code null} = 读不出来（未知）</b>。
     *                为什么是包装类型：原来它是 {@code int}，读不到时只能填 0，而 0 在回查里
     *                的含义是「查过了，确实没有差异」——两件事被压成同一个数，用户于是被告知
     *                「与基线无文件差异」，实际上是我们没取到（v1.3 实机缺陷）。
     *                这也与本仓「null = 不知道」的一贯口径一致。
     * @param diffError 仅当 {@code changedFileCount == null} 时有值：读 diff 失败的原因。
     *                写进回查 {@code reason} 供排障，不参与放行判定。
     */
    public record CommitInfo(boolean exists, String sha, String authorName, String authorEmail,
                             String committerName, String committerEmail, String message,
                             Integer changedFileCount, List<String> changedFiles, List<String> parents,
                             String diffError) {

        /** 兼容构造：不关心 parents / diffError 的调用点（Mock 播种、GitHub 侧）保持原样不动。 */
        public CommitInfo(boolean exists, String sha, String authorName, String authorEmail,
                          String committerName, String committerEmail, String message,
                          Integer changedFileCount, List<String> changedFiles) {
            this(exists, sha, authorName, authorEmail, committerName, committerEmail, message,
                    changedFileCount, changedFiles, List.of(), null);
        }

        /** 兼容构造：带 parents、不需要 diffError 的调用点。 */
        public CommitInfo(boolean exists, String sha, String authorName, String authorEmail,
                          String committerName, String committerEmail, String message,
                          Integer changedFileCount, List<String> changedFiles, List<String> parents) {
            this(exists, sha, authorName, authorEmail, committerName, committerEmail, message,
                    changedFileCount, changedFiles, parents, null);
        }

        /** 变更文件数是否<b>已知</b>。回查放行前必须问这一位：未知不许当成「没有变更」。 */
        public boolean changedFileCountKnown() {
            return changedFileCount != null;
        }
    }

    /** MR 信息。 */
    public record MrInfo(boolean exists, String iid, String webUrl, String state) {
    }

    /**
     * 两个 ref 之间的文件差异（基线 → 分支），回查判「有没有交付内容」用。
     *
     * <p><b>为什么需要它</b>：单 commit 的 diff 回答的是「这一个提交改了什么」，
     * 不是「这条分支相对基线有没有交付」。在默认分支上随便一个提交，前者非 0、后者为 0——
     * 用前者当放行依据，等于让「在 main 上回查」也能通过。</p>
     *
     * <p><b>{@code ancestry} 与 {@code changedFiles} 是两件事，不许互相替代</b>：
     * 差异列表回答「有没有不同」（与方向无关），祖先关系回答「谁在前」。
     * 报告提交比代码提交<b>早</b>时，{@code compare(code → report)} 同样返回一堆 diff——
     * 拿差异非空判「报告在后」，会在方向完全相反时给出 E4。</p>
     *
     * @param changedFiles 变更文件路径（{@code new_path}，空则 {@code old_path}）
     * @param error        读失败的原因；<b>非 null 表示「未知」，不是「没有差异」</b>
     * @param baseSha      比较起点（回填请求里的 from）
     * @param headSha      比较终点（回填请求里的 to）
     * @param ancestry     祖先关系（见 {@link AncestryState}）。GitLab 恒为
     *                     {@link AncestryState#UNSUPPORTED}：该平台的 compare 响应里没有这个信息，
     *                     要判定得再调 {@code merge_base}，那是本笔不做的新能力
     */
    public record CompareInfo(List<String> changedFiles, String error, String baseSha, String headSha,
                              AncestryState ancestry,
                              /**
                               * 变更清单是否被上游截断（GitHub 的 {@code files[]} 超过 300 条时上游裁掉）。
                               *
                               * <p>{@code true} 表示 {@link #changedFiles()} <b>不完整</b>。回查判"有没有差异"
                               * 时这不影响（{@code > 0} 照样成立），但 P7 的「对账差额」要的是<b>精确列表</b>：
                               * 截断时算出的差额会偏少，所以必须把"不完整"这件事显式带出去，
                               * 而不是给一个看起来完整的错误答案。</p>
                               */
                              boolean truncated) {

        /**
         * 四参兼容构造：<b>祖先关系未知</b>。
         *
         * <p>留给只关心「有没有差异」的既有调用方与测试：它们没有播种祖先关系，
         * 默认成 {@link AncestryState#UNKNOWN} 是唯一诚实的取值
         * （默认成 DESCENDANT 会让「忘了播种」的用例测出一个假的 E4）。</p>
         */
        public CompareInfo(List<String> changedFiles, String error, String baseSha, String headSha) {
            this(changedFiles, error, baseSha, headSha, AncestryState.UNKNOWN, false);
        }

        /** 五参兼容构造：<b>未截断</b>（GitLab 的 compare 不截断）。 */
        public CompareInfo(List<String> changedFiles, String error, String baseSha, String headSha,
                           AncestryState ancestry) {
            this(changedFiles, error, baseSha, headSha, ancestry, false);
        }

        /** 差异是否<b>已知</b>。未知不许当成 0，也不许当成通过。 */
        public boolean known() {
            return error == null;
        }

        /** 差异文件数（未知时为 0，调用方必须先看 {@link #known()}）。 */
        public int count() {
            return changedFiles == null ? 0 : changedFiles.size();
        }

        /** 祖先关系（永不为 null）。 */
        public AncestryState ancestry() {
            return ancestry == null ? AncestryState.UNKNOWN : ancestry;
        }

        /** 换一个祖先关系（播种 mock 与测试构造用；差异结论不动）。 */
        public CompareInfo withAncestry(AncestryState state) {
            return new CompareInfo(changedFiles, error, baseSha, headSha,
                    state == null ? AncestryState.UNKNOWN : state);
        }

        /** 构造「读失败」的结果（未知，不编 0；祖先关系也未知）。 */
        public static CompareInfo unknown(String baseSha, String headSha, String error) {
            return new CompareInfo(List.of(), error, baseSha, headSha, AncestryState.UNKNOWN);
        }
    }

    /** MR approve 信息。 */
    public record ApprovalsInfo(boolean approved, String state, List<String> approvedBy) {
    }

    /** GitLab 用户信息（凭据校验 / 邮箱映射）。 */
    public record UserInfo(boolean valid, String username) {
    }

    /**
     * 一条 MR 评审意见（discussions 里的一个 note 解析后的形状）。
     *
     * @param gitlabNoteId    GitLab note id（幂等键的一半：与 repoId 组成唯一键）
     * @param discussionId    GitLab discussion id（可空：不是所有版本都在 payload 里给）
     * @param noteType        {@code DIFF_NOTE}（带 position）/ {@code OVERALL_NOTE}（无 position）
     * @param filePath        {@code position.new_path}，空则 {@code old_path}；整体评论为 null
     * @param lineNumber      {@code position.new_line} → 空则 {@code old_line} → 都空则 null
     * @param authorUsername  GitLab 账号名
     * @param body            意见原文，<b>不截断、不改写</b>
     * @param resolved        <b>照抄</b> GitLab；{@code null} = 不适用（GitLab 未给可解决语义），
     *                        不是"未解决"。填 false 等于平台替评审人做了判定（PRD U2）
     * @param gitlabCreatedAt GitLab 侧创建时间
     * @param gitlabUpdatedAt GitLab 侧更新时间，只作"要不要刷 body"的判据
     */
    public record DiscussionNote(long gitlabNoteId, String discussionId, String noteType, String filePath,
                                 Integer lineNumber, String authorUsername, String body, Boolean resolved,
                                 Instant gitlabCreatedAt, Instant gitlabUpdatedAt) {
    }

    /**
     * 一次 discussions 拉取的结果。
     *
     * @param notes         解析成功的意见（保持上游顺序）
     * @param skippedSystem 被跳过的系统消息条数（{@code system=true}，不是人写的意见）
     * @param failed        单条解析失败的条数（只丢该条 + WARN，整批不抛）
     * @param pagesFetched  实际请求的页数（AC20 断言"250 条 → 3 次"，也用于排障时说明"只取到几页"）
     */
    public record DiscussionsResult(List<DiscussionNote> notes, int skippedSystem, int failed,
                                    int pagesFetched) {
    }
}
