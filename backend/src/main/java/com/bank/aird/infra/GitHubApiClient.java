package com.bank.aird.infra;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitHubConfig;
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
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * GitHub REST 客户端（OkHttp 封装，与 {@link GitLabApiClient} 平级）。
 *
 * <h2>为什么单开一个类而不是把 GitLab 那套参数化</h2>
 * <p>两家的差别不是端点前缀，而是<b>协议语义</b>，参数化不了：</p>
 * <ol>
 *   <li><b>建分支</b>：GitLab 一次 {@code POST /repository/branches?branch&ref}；GitHub 要先
 *       {@code GET /git/ref/heads/{base}} 拿到基线 SHA，再 {@code POST /git/refs} 显式给出 sha。</li>
 *   <li><b>提交</b>：GitLab 的 Commits API 一次 {@code POST /repository/commits} 就能原子写多文件
 *       （{@code actions[]}）；GitHub 的 Contents API 一次只能写一个文件，要让「一批文件 = 一个 commit」
 *       必须走 Git Data API 三连：建树 → 建 commit → 移动 ref。见 {@link #commitFiles}。</li>
 *   <li><b>MR 审批</b>：GitHub 没有 approve 端点（review 与 approve 是两回事），本轮不实现，
 *       调用方须自行降级并明示「未支持」。</li>
 *   <li><b>Webhook 签名</b>：GitLab 用 {@code X-Gitlab-Token} 明文比对，GitHub 用
 *       {@code X-Hub-Signature-256} HMAC-SHA256。本轮不实现，见类尾 TODO。</li>
 * </ol>
 *
 * <h2>复用 GitLab 的返回 record</h2>
 * <p>{@link GitLabApiClient.BranchInfo} / {@link GitLabApiClient.MrInfo} 只是 DTO
 * （exists / name / commitSha、exists / iid / webUrl / state），不含任何 GitLab 专有语义。复用它们可以让
 * {@code GitLabSyncService}、{@code PlatformGenCoordinator}、控制器与全部既有测试的签名一字不改，
 * 把「接 GitHub」的改动面压到最小。名字带 GitLab 是历史包袱，代价远小于全链路改类型。</p>
 *
 * <h2>Mock 模式</h2>
 * <p>{@code app.github.mock=true}（默认）时返回模拟响应并记录调用，使模式A 全链路在无外网、
 * 无 PAT 的环境也能跑通——与 GitLab 侧同一套纪律，也让单测不依赖网络（构建机无外网是硬约束）。</p>
 */
@Component
public class GitHubApiClient {

    private static final Logger log = LoggerFactory.getLogger(GitHubApiClient.class);
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final String ACCEPT = "application/vnd.github+json";

    private final GitHubConfig gitHubConfig;
    private final ObjectMapper mapper = new ObjectMapper();

    // ---------- Mock 状态（内存，仅 mock 模式使用） ----------
    private final Map<String, Map<String, GitLabApiClient.BranchInfo>> mockBranches = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> mockPrSeq = new ConcurrentHashMap<>();
    private final Map<String, GitLabApiClient.MrInfo> mockPulls = new ConcurrentHashMap<>();
    /** PR 的 head 分支（mock：键 repoRef+"#"+iid → head 分支），供「按分支查已有 open PR」。 */
    private final Map<String, String> mockPullHeads = new ConcurrentHashMap<>();
    /** PR 描述（mock：键 repoRef+"#"+number → body），供回填前先读现状（A2）。 */
    private final Map<String, String> mockPullBodies = new ConcurrentHashMap<>();
    /** PR 的 review 事件（mock：键 repoRef+"#"+number → 按时间升序的列表），供 approve 判定（A2）。 */
    private final Map<String, List<Review>> mockReviews = new ConcurrentHashMap<>();
    /** Mock 模式下登记过的 commit（键：repoRef + "|" + sha），供 getCommit 回查。 */
    private final Map<String, GitLabApiClient.CommitInfo> mockCommits = new ConcurrentHashMap<>();
    /** Mock：ref → (路径 → 内容)，供恢复任务核对内容哈希。 */
    private final Map<String, Map<String, String>> mockRefFiles = new ConcurrentHashMap<>();
    /** compare 结果（mock：键 compareKey），V37 起回查判「相对基线有没有交付」。 */
    /** GitHub compare 的 {@code files[]} 上游上限：达到这个数就必须当作"可能被截断"。 */
    private static final int GITHUB_COMPARE_FILE_CAP = 300;

    /**
     * compare 的 {@code files[]} 是否被上游截断。
     *
     * <p>GitHub 在 300 条处裁掉且不告诉你总数，所以恰好 300 时<b>无法区分</b>"正好 300"与"超过 300"——
     * 按"可能被截断"处理。宁可说"不完整"，也不要给一个看起来完整的错误答案。</p>
     *
     * @param fileCount 上游返回的文件条数
     * @return true = 可能不完整
     */
    public static boolean compareTruncated(int fileCount) {
        return fileCount >= GITHUB_COMPARE_FILE_CAP;
    }

    private final Map<String, GitLabApiClient.CompareInfo> mockCompares = new ConcurrentHashMap<>();
    /** compare 失败注入（mock：键 compareKey → 原因），用来验证「未知 ≠ 没有差异」。 */
    private final Map<String, String> mockCompareErrors = new ConcurrentHashMap<>();
    /** 归档结果（mock：键 archiveKey(repoRef, ref)），供 E3 的代码树对账（V40）播种。 */
    private final Map<String, byte[]> mockArchives = new ConcurrentHashMap<>();
    /** 归档失败注入（mock：键 archiveKey → 错误原因），用来验证「未取得 ≠ 不存在」。 */
    private final Map<String, String> mockArchiveErrors = new ConcurrentHashMap<>();
    private final List<String> callLog = new ArrayList<>();

    private volatile OkHttpClient httpClient;

    public GitHubApiClient(GitHubConfig gitHubConfig) {
        this.gitHubConfig = gitHubConfig;
    }

    public boolean isMock() {
        return gitHubConfig.isMock();
    }

    // ---------- 能力清单（本轮四个；approve / webhook 见类尾 TODO） ----------

    /**
     * 建分支。
     *
     * <p><b>与 GitLab 的差异</b>：GitHub 的建引用端点必须显式给 sha，所以先
     * {@code GET /repos/{repo}/git/ref/heads/{fromRef}} 取基线 commit，再 {@code POST /repos/{repo}/git/refs}
     * 建 {@code refs/heads/{branchName}}。一次建分支由 1 次调用变成 2 次（基线不存在时 3 次：回退到默认分支）。</p>
     *
     * <p>幂等：分支已存在时 GitHub 返回 422，本方法回读该 ref 并返回 {@code exists=true}，
     * 与 GitLab 侧「建分支失败则回查」的行为保持一致。</p>
     *
     * @param repoRef  GitHub 仓库全名 {@code owner/repo}
     * @param fromRef  基线分支（空则用默认分支）
     * @param token    PAT（库中不存明文，由调用方解析后传入）
     */
    public GitLabApiClient.BranchInfo createBranch(String repoRef, String branchName,
                                                   String fromRef, String token) {
        String base = (fromRef == null || fromRef.isBlank()) ? gitHubConfig.getDefaultBranch() : fromRef;
        if (isMock()) {
            String sha = pseudoSha(repoRef + "|" + branchName + "|" + base);
            mockBranches.computeIfAbsent(repoRef, k -> new ConcurrentHashMap<>())
                    .put(branchName, new GitLabApiClient.BranchInfo(true, branchName, sha));
            // 基线 commit 也要可查：回查链路会先建分支再查 commit，
            // 若这里不登记，Mock 模式下每次回查都落 exists=false，本地与 E2E 上模式B 走不通。
            mockCommits.putIfAbsent(commitKey(repoRef, sha),
                    new GitLabApiClient.CommitInfo(true, sha, null, null, null, null,
                            "init " + branchName, 0, List.of()));
            record("createBranch " + repoRef + " " + branchName + " from " + base);
            return new GitLabApiClient.BranchInfo(true, branchName, sha);
        }
        String baseSha = readRefSha(repoRef, base, token);
        if (baseSha == null) {
            throw BusinessException.notFound("GitHub 基线分支不存在：" + base + "（仓库 " + repoRef + "）");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ref", "refs/heads/" + branchName);
        body.put("sha", baseSha);
        JsonNode node = call("POST", base() + "/repos/" + repoPath(repoRef) + "/git/refs", toJson(body), token, true);
        if (node == null) {
            // 已存在（422）或其它非 2xx：回读一次，存在即视为成功（幂等）
            GitLabApiClient.BranchInfo existing = getBranch(repoRef, branchName, token);
            if (existing != null && existing.exists()) {
                return existing;
            }
            throw new BusinessException(500, "GitHub 建分支失败：" + repoRef + " " + branchName);
        }
        return new GitLabApiClient.BranchInfo(true, branchName, node.path("object").path("sha").asText(baseSha));
    }

    /**
     * 把一批文件作为<b>一个</b> commit 提交到指定分支。
     *
     * <h3>为什么不用 Contents API</h3>
     * <p>Contents API（{@code PUT /contents/{path}}）一次只能写一个文件，每个文件都会产生<b>独立 commit</b>。
     * 平台的产物提交要求「一批文件一个 commit」（commit message 里带需求的 8 字段 Trailer，按 commit 审计），
     * 一个文件一个 commit 会让审计粒度完全错掉，也会把 MR diff 变成一串碎片。</p>
     *
     * <h3>实际调用序列（共 5 次）</h3>
     * <ol>
     *   <li>{@code GET /git/ref/heads/{branch}} → 分支头 commit SHA</li>
     *   <li>{@code GET /git/commits/{sha}} → 该 commit 的 tree SHA</li>
     *   <li>{@code POST /git/trees}（{@code base_tree} + {@code tree[]}，条目直接带 {@code content}，无需先建 blob）
     *       → 新 tree SHA</li>
     *   <li>{@code POST /git/commits}（{@code message} + {@code tree} + {@code parents[0]}，可带 {@code author}）
     *       → 新 commit SHA</li>
     *   <li>{@code PATCH /git/refs/heads/{branch}} → 把分支指到新 commit</li>
     * </ol>
     * <p>即 Chief 说的「三连」再加两次必要的读取。相比 GitLab 的 1 次调用是显著变重，
     * 但这是 GitHub 侧唯一能保持「一批文件 = 一个 commit」的路子，不为省调用数牺牲审计粒度。</p>
     *
     * <h3>身份语义</h3>
     * <p>{@code author} 由入参注入；<b>committer 恒为 PAT 持有者</b>（GitHub 与 GitLab 一样，
     * committer = 执行 API 调用的账号），调用方须如实记录，不得把 committer 写成 author。</p>
     *
     * <p>删除：{@code action=delete} 的文件在 tree 条目里用 {@code sha: null} 表示（GitHub 的删除语义）。</p>
     */
    public CommitPublisher.CommitResult commitFiles(String repoRef, String branchName, String message,
                                                    List<CommitPublisher.FileBlob> files,
                                                    CommitPublisher.GitAuthor author, String token) {
        List<CommitPublisher.FileBlob> safeFiles = files == null ? List.of() : files;
        if (isMock()) {
            String sha = pseudoSha(repoRef + "|" + branchName + "|" + message + "|" + safeFiles.size());
            List<String> paths = new ArrayList<>();
            for (CommitPublisher.FileBlob f : safeFiles) {
                paths.add(f.filePath());
            }
            String authorName = author == null ? null : author.name();
            String authorEmail = author == null ? null : author.email();
            // committer 恒为 PAT 持有者；Mock 下没有真实的「谁在用这个 token」，
            // 就如实复用 author —— 不编一个平台账号出来冒充。
            mockCommits.put(commitKey(repoRef, sha), new GitLabApiClient.CommitInfo(true, sha,
                    authorName, authorEmail, authorName, authorEmail, message, safeFiles.size(), paths));
            mockBranches.computeIfAbsent(repoRef, k -> new ConcurrentHashMap<>())
                    .put(branchName, new GitLabApiClient.BranchInfo(true, branchName, sha));
            // 内容也留下，理由同 GitLab 侧：恢复任务要按分支上的真实内容算哈希认领一次提交。
            Map<String, String> refFiles = mockRefFiles.computeIfAbsent(refKey(repoRef, branchName),
                    k -> new ConcurrentHashMap<>());
            for (CommitPublisher.FileBlob f : safeFiles) {
                if ("delete".equalsIgnoreCase(f.action())) {
                    refFiles.remove(f.filePath());
                } else {
                    refFiles.put(f.filePath(), f.content() == null ? "" : f.content());
                }
            }
            record("commitFiles " + repoRef + " " + branchName + " files=" + safeFiles.size());
            return new CommitPublisher.CommitResult(sha, endpoint() + "/" + repoRef + "/commit/" + sha,
                    safeFiles.size());
        }
        if (safeFiles.isEmpty()) {
            throw BusinessException.badRequest("GitHub 提交内容为空：没有要提交的文件");
        }
        String headSha = readRefSha(repoRef, branchName, token);
        if (headSha == null) {
            throw BusinessException.notFound("GitHub 目标分支不存在：" + branchName + "（仓库 " + repoRef + "）");
        }
        String baseTree = readTreeSha(repoRef, headSha, token);
        if (baseTree == null) {
            throw new BusinessException(500, "GitHub 读取基线 tree 失败：" + repoRef + " @" + headSha);
        }

        List<Map<String, Object>> entries = new ArrayList<>();
        for (CommitPublisher.FileBlob f : safeFiles) {
            Map<String, Object> e = new LinkedHashMap<>();
            String path = f.filePath() == null ? "" : f.filePath().replace('\\', '/');
            if (path.isBlank()) {
                continue;
            }
            e.put("path", path);
            e.put("mode", "100644");
            e.put("type", "blob");
            if ("delete".equalsIgnoreCase(f.action())) {
                e.put("sha", null);
            } else {
                e.put("content", f.content() == null ? "" : f.content());
            }
            entries.add(e);
        }
        if (entries.isEmpty()) {
            throw BusinessException.badRequest("GitHub 提交内容为空：没有合法的文件路径");
        }

        Map<String, Object> treeBody = new LinkedHashMap<>();
        treeBody.put("base_tree", baseTree);
        treeBody.put("tree", entries);
        JsonNode treeNode = call("POST", base() + "/repos/" + repoPath(repoRef) + "/git/trees",
                toJson(treeBody), token, false);
        String newTree = treeNode == null ? null : treeNode.path("sha").asText(null);
        if (newTree == null) {
            throw new BusinessException(500, "GitHub 建 tree 失败：" + repoRef);
        }

        Map<String, Object> commitBody = new LinkedHashMap<>();
        commitBody.put("message", message == null ? "" : message);
        commitBody.put("tree", newTree);
        commitBody.put("parents", List.of(headSha));
        if (author != null && author.name() != null) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("name", author.name());
            a.put("email", author.email());
            commitBody.put("author", a);
        }
        JsonNode commitNode = call("POST", base() + "/repos/" + repoPath(repoRef) + "/git/commits",
                toJson(commitBody), token, false);
        String newSha = commitNode == null ? null : commitNode.path("sha").asText(null);
        if (newSha == null) {
            throw new BusinessException(500, "GitHub 建 commit 失败：" + repoRef);
        }

        Map<String, Object> refBody = new LinkedHashMap<>();
        refBody.put("sha", newSha);
        refBody.put("force", false);
        call("PATCH", base() + "/repos/" + repoPath(repoRef) + "/git/refs/heads/" + enc(branchName),
                toJson(refBody), token, false);

        return new CommitPublisher.CommitResult(newSha,
                endpoint() + "/" + repoRef + "/commit/" + newSha, entries.size());
    }

    /**
     * 建 Pull Request（对应 GitLab 的 MR）。
     *
     * <p>{@code owner/repo} + {@code head} 可以直接写分支名（同仓库内 PR）。返回的 {@code iid} 为 PR number。</p>
     *
     * <p><b>approve 未支持</b>：GitHub 没有「approve」这个写端点，审批态只能从
     * {@code POST /pulls/{n}/reviews}（提交 review）与 {@code GET /pulls/{n}/reviews} 推导，且语义与
     * GitLab 的 required approvals 不同。本轮<b>不实现</b>，调用方在 GitHub 仓库上不得把
     * 「未查到审批」当成「已审批」——只能明示「该平台未支持审批回查」。</p>
     */
    public GitLabApiClient.MrInfo createMergeRequest(String repoRef, String sourceBranch, String targetBranch,
                                                     String title, String description, String token) {
        if (isMock()) {
            int num = mockPrSeq.computeIfAbsent(repoRef, k -> new AtomicInteger(0)).incrementAndGet();
            String iid = String.valueOf(num);
            String url = endpoint() + "/" + repoRef + "/pull/" + iid;
            mockPulls.put(repoRef + "#" + iid, new GitLabApiClient.MrInfo(true, iid, url, "open"));
            mockPullHeads.put(repoRef + "#" + iid, sourceBranch);
            record("createMergeRequest " + repoRef + " " + sourceBranch + "->" + targetBranch);
            return new GitLabApiClient.MrInfo(true, iid, url, "open");
        }
        String target = (targetBranch == null || targetBranch.isBlank())
                ? gitHubConfig.getDefaultBranch() : targetBranch;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", title == null ? "" : title);
        body.put("head", sourceBranch);
        body.put("base", target);
        body.put("body", description == null ? "" : description);
        JsonNode node = call("POST", base() + "/repos/" + repoPath(repoRef) + "/pulls", toJson(body), token, true);
        if (node == null) {
            return new GitLabApiClient.MrInfo(false, null, null, "unknown");
        }
        return new GitLabApiClient.MrInfo(true, node.path("number").asText(null),
                node.path("html_url").asText(null), node.path("state").asText(null));
    }

    // ---------- 能力：PR 状态 / review approve / 描述读写（模式B 认领回查，A2） ----------

    /**
     * 读一个 PR 的状态（{@code GET /repos/{owner}/{repo}/pulls/{number}}）。
     *
     * <p><b>GitHub 没有 {@code merged} 这个 state</b>：合并后 state 仍是 {@code closed}，
     * 是否合并要看 {@code merged} 布尔位。出参沿用 {@link GitLabApiClient.MrInfo}（与 GitLab 共用），
     * 所以这里把 {@code merged=true} 翻译成 {@code "merged"}——否则「未认领却已合并」的绕过检测
     * 在 GitHub 上永远看不到合并，等于这道闸对 GitHub 客户不存在。</p>
     *
     * <p><b>失败语义</b>：401/403 → 抛「凭据无权」（<b>不是</b>「未合并」）；
     * 404 → 抛「PR 不存在」（我们查的是自己建过的号，查无此号说明平台记录过期了，
     * 编一个 {@code unknown} 会把「数据不一致」藏起来）；5xx → 原样上抛。
     * 三种情况都不许落成「查过了，没有」。</p>
     *
     * @param repoRef GitHub 仓库全名 {@code owner/repo}
     * @param number  PR 号
     * @param token   读凭据
     * @return PR 状态（{@code open} / {@code closed} / {@code merged}）
     */
    public GitLabApiClient.MrInfo getMergeRequest(String repoRef, String number, String token) {
        String key = repoRef + "#" + number;
        if (isMock()) {
            record("getMergeRequest " + key);
            GitLabApiClient.MrInfo info = mockPulls.get(key);
            return info == null ? new GitLabApiClient.MrInfo(false, number, null, "unknown") : info;
        }
        String url = base() + "/repos/" + repoPath(repoRef) + "/pulls/" + enc(String.valueOf(number));
        JsonNode node = callOrTranslate("GET", url, null, token, repoRef, number);
        boolean merged = node.path("merged").asBoolean(false);
        String state = merged ? "merged" : node.path("state").asText("unknown");
        return new GitLabApiClient.MrInfo(true, node.path("number").asText(number),
                node.path("html_url").asText(null), state);
    }

    /**
     * 读 PR 的描述（body）。
     *
     * <p>回填 {@code Reviewed-by} 前必须先读现在是什么：不知道现状就只能覆盖式写，
     * 而覆盖会把客户在 PR 描述里写的发布说明一起冲掉。</p>
     *
     * @param repoRef GitHub 仓库全名
     * @param number  PR 号
     * @param token   读凭据
     * @return 当前描述（PR 存在但 body 为空时返回空串）
     */
    public String getMergeRequestDescription(String repoRef, String number, String token) {
        String key = repoRef + "#" + number;
        if (isMock()) {
            record("getMergeRequestDescription " + key);
            String body = mockPullBodies.get(key);
            return body == null ? "" : body;
        }
        String url = base() + "/repos/" + repoPath(repoRef) + "/pulls/" + enc(String.valueOf(number));
        JsonNode node = callOrTranslate("GET", url, null, token, repoRef, number);
        return node.path("body").isNull() ? "" : node.path("body").asText("");
    }

    /**
     * 读 PR 的 approve 状态（{@code GET /repos/{owner}/{repo}/pulls/{number}/reviews}）。
     *
     * <h3>GitLab 的 approve 与 GitHub 的 APPROVED review 不是一回事</h3>
     * <p>GitLab 的 approve 是一个<b>可撤销的状态位</b>（{@code approved_by} 列表，撤销即移出）。
     * GitHub 没有任何"状态位"，只有一串<b>review 事件</b>（APPROVED / CHANGES_REQUESTED /
     * COMMENTED / DISMISSED / PENDING）。因此这里必须定义清楚"已 approve"是什么意思：</p>
     * <ul>
     *   <li><b>按 reviewer 取各自最新一条 review</b>（按 {@code submitted_at}，同刻按数组顺序），
     *       只有最新一条才算数——旧 approve 不会因为"曾经点过"而一直有效；</li>
     *   <li>只要有任何一位 reviewer 的最新一条是 {@code CHANGES_REQUESTED} → <b>判未 approve</b>
     *       （一个仍然有效的"要求修改"不能被别人的 approve 盖过去）；</li>
     *   <li>否则只要有任一 reviewer 的最新一条是 {@code APPROVED} → 通过。</li>
     * </ul>
     *
     * <p><b>"撤销 approve"在 GitHub 上怎么解释</b>：GitHub 没有撤销按钮，表现为后续事件——
     * reviewer 再发一条 {@code CHANGES_REQUESTED}（或被 dismiss 成 {@code DISMISSED}）。
     * 两种都会成为该 reviewer 的最新一条，于是自动落进上面两条规则：前者判未 approve 并说明
     * 「最新 review 为 CHANGES_REQUESTED」，后者既不是 APPROVED 也不阻塞，视为未 approve。</p>
     *
     * @param repoRef GitHub 仓库全名
     * @param number  PR 号
     * @param token   读凭据
     * @return approve 结论（{@code state} 取值 {@code approved} / {@code changes_requested} /
     *         {@code review_required}）
     */
    public GitLabApiClient.ApprovalsInfo getMrApprovals(String repoRef, String number, String token) {
        String key = repoRef + "#" + number;
        if (isMock()) {
            record("getMrApprovals " + key);
            List<Review> seeded = mockReviews.get(key);
            if (seeded == null || seeded.isEmpty()) {
                // 没播种 = 还没有任何 review（GitHub 新建 PR 的真实状态），不是「查不到」
                return new GitLabApiClient.ApprovalsInfo(false, "review_required", List.of());
            }
            return judge(seeded);
        }
        // per_page=100：一个 PR 的 review 条数远超 100 的极少；真超了也只是少看几条旧记录，
        // 而"取最新一条"的语义不受影响（最新一定在最后一页……所以这里翻到最后一页）。
        String url = base() + "/repos/" + repoPath(repoRef) + "/pulls/" + enc(String.valueOf(number))
                + "/reviews?per_page=100";
        JsonNode node = callOrTranslate("GET", url, null, token, repoRef, number);
        List<Review> reviews = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode r : node) {
                reviews.add(new Review(
                        r.path("user").path("login").asText(""),
                        r.path("state").asText(""),
                        r.path("submitted_at").asText("")));
            }
        }
        return judge(reviews);
    }

    /**
     * 覆盖式更新 PR 描述（{@code PATCH /repos/{owner}/{repo}/pulls/{number}}，<b>只改 body</b>）。
     *
     * <p>只把 {@code body} 放进请求体：PATCH 是局部更新，但把 title/state 一起带上等于顺手
     * 改了别人正在编辑的东西。</p>
     *
     * @param repoRef     GitHub 仓库全名
     * @param number      PR 号
     * @param description 新描述（null 视为空串）
     * @param token       <b>写路径</b>凭据（回填是写操作，不能用只读凭据）
     * @return 更新后的 PR 信息
     */
    public GitLabApiClient.MrInfo updateMergeRequestDescription(String repoRef, String number,
                                                               String description, String token) {
        String key = repoRef + "#" + number;
        if (isMock()) {
            record("updateMergeRequestDescription " + key);
            mockPullBodies.put(key, description == null ? "" : description);
            GitLabApiClient.MrInfo info = mockPulls.get(key);
            return info == null ? new GitLabApiClient.MrInfo(true, number, null, "open") : info;
        }
        String url = base() + "/repos/" + repoPath(repoRef) + "/pulls/" + enc(String.valueOf(number));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("body", description == null ? "" : description);
        JsonNode node = callOrTranslate("PATCH", url, toJson(body), token, repoRef, number);
        return new GitLabApiClient.MrInfo(true, node.path("number").asText(number),
                node.path("html_url").asText(null), node.path("state").asText("unknown"));
    }

    /** 一条 review 事件（只留判定要用的三个字段）。 */
    public record Review(String login, String state, String submittedAt) {
    }

    /**
     * 把 review 事件序列判成 approve 结论（口径见 {@link #getMrApprovals}）。
     *
     * @param reviews 按时间升序的 review 事件（GitHub 返回的顺序）
     * @return 结论
     */
    static GitLabApiClient.ApprovalsInfo judge(List<Review> reviews) {
        // 每个 reviewer 只留最新一条：旧 approve 不许因为"曾经点过"而一直有效
        Map<String, Review> latest = new LinkedHashMap<>();
        for (Review r : reviews) {
            String login = r.login() == null || r.login().isBlank() ? "（未知用户）" : r.login();
            Review prev = latest.get(login);
            if (prev == null || compareSubmitted(prev.submittedAt(), r.submittedAt()) <= 0) {
                latest.put(login, new Review(login, r.state(), r.submittedAt()));
            }
        }
        List<String> approvedBy = new ArrayList<>();
        String blockingLogin = null;
        for (Review r : latest.values()) {
            if ("APPROVED".equalsIgnoreCase(r.state())) {
                approvedBy.add(r.login());
            } else if ("CHANGES_REQUESTED".equalsIgnoreCase(r.state())) {
                blockingLogin = r.login();
            }
        }
        if (blockingLogin != null) {
            return new GitLabApiClient.ApprovalsInfo(false, "changes_requested", approvedBy);
        }
        if (!approvedBy.isEmpty()) {
            return new GitLabApiClient.ApprovalsInfo(true, "approved", approvedBy);
        }
        return new GitLabApiClient.ApprovalsInfo(false, "review_required", List.of());
    }

    /** 时间串比较（ISO-8601 字典序即可；缺失按最早算）。 */
    private static int compareSubmitted(String a, String b) {
        String x = a == null ? "" : a;
        String y = b == null ? "" : b;
        return x.compareTo(y);
    }

    /**
     * 调 GitHub 并把「查不了」与「查到了」分清楚。
     *
     * <p>这一层存在的唯一理由：<b>401/403 与 404 绝不能落成"未 approve"</b>。
     * 前者是凭据问题（换 token 就好），后者是数据过期（PR 号不对）。两者对用户意味着完全不同的动作，
     * 而「未 approve」意味着「等人去点通过」——三个结论里最不需要用户动手的那个。</p>
     *
     * @return 响应 JSON（永不为 null）
     */
    private JsonNode callOrTranslate(String method, String url, String json, String token,
                                     String repoRef, String number) {
        try {
            return call(method, url, json, token, false);
        } catch (UpstreamHttpException e) {
            if (e.isAuthorizationFailure()) {
                throw new BusinessException(403, "GitHub 凭据无权访问 PR " + repoRef + "#" + number
                        + "（HTTP " + e.status() + "）：请确认 Token 具备该仓库的 pull_request 读权限；"
                        + "本次无法判定，不要按已通过处理");
            }
            if (e.status() == 404) {
                throw BusinessException.notFound("PR 不存在：" + repoRef + "#" + number
                        + "（HTTP 404）——平台记录的 PR 号可能已过期，请重新建 PR 或核对 mr_iid");
            }
            throw e;
        }
    }

    /**
     * 按<b>head 分支</b>查该分支上是否已有 open 的 PR（恢复任务补建 MR 前的查重）。
     *
     * <p>与 GitLab 侧同一纪律：建 MR 在 HTTP 层面不幂等，「上次其实建成功了只是没等到响应」
     * 时不查再建就会造出第二个 PR，同一需求出现两条评审线。先查、查到就认领那个 number。</p>
     *
     * <p>只认 {@code state=open}：closed / merged 不算「已经有了」。GitHub 的 PR 状态字段是
     * {@code open}/{@code closed}（没有 {@code merged}，合并后即 closed），所以这里
     * 同时接受 {@code open} 与 {@code opened}（后者是 GitLab 的叫法，出参类型共用）。</p>
     */
    public GitLabApiClient.MrInfo findOpenMergeRequestByBranch(String repoRef, String sourceBranch, String token) {
        if (sourceBranch == null || sourceBranch.isBlank()) {
            return new GitLabApiClient.MrInfo(false, null, null, "unknown");
        }
        if (isMock()) {
            record("findOpenMergeRequestByBranch " + repoRef + " " + sourceBranch);
            for (Map.Entry<String, GitLabApiClient.MrInfo> e : mockPulls.entrySet()) {
                if (!sourceBranch.equals(mockPullHeads.get(e.getKey()))) {
                    continue;
                }
                GitLabApiClient.MrInfo info = e.getValue();
                if (info != null && info.exists() && isOpenState(info.state())) {
                    return info;
                }
            }
            return new GitLabApiClient.MrInfo(false, null, null, "unknown");
        }
        String url = base() + "/repos/" + repoPath(repoRef) + "/pulls"
                + "?state=open&head=" + enc(repoRef.contains("/")
                        ? repoRef.split("/")[0] + ":" + sourceBranch : sourceBranch);
        JsonNode node = call("GET", url, null, token, true);
        if (node == null || !node.isArray() || node.isEmpty()) {
            return new GitLabApiClient.MrInfo(false, null, null, "unknown");
        }
        JsonNode first = node.get(0);
        return new GitLabApiClient.MrInfo(true, first.path("number").asText(null),
                first.path("html_url").asText(null), first.path("state").asText(null));
    }

    /** GitHub 的 PR 状态是 {@code open}；GitLab 共用出参时会返回 {@code opened}。 */
    private static boolean isOpenState(String state) {
        return "open".equalsIgnoreCase(state) || "opened".equalsIgnoreCase(state);
    }

    /**
     * 取仓库归档（zip）。
     *
     * <p>GitHub 用 {@code GET /repos/{repo}/zipball/{ref}}，会 302 到 codeload.github.com 的签名地址；
     * OkHttp 默认跟随重定向，所以这里不需要手工处理。归档内文件都带一层
     * {@code <owner>-<repo>-<sha>/} 前缀，与 GitLab 的 archive 结构一致，解包逻辑可共用。</p>
     */
    public byte[] getProjectArchive(String repoRef, String ref, String format, String token) {
        if (isMock()) {
            record("getProjectArchive " + repoRef + " ref=" + ref);
            String key = repoRef + "@" + (ref == null ? "" : ref);
            String injected = mockArchiveErrors.get(key);
            if (injected != null) {
                // 模拟「上游读不回来」：抛错而不是返回空归档——
                // 空归档会被上层读成「树里确实没有这个文件」，那是把没读到写成没有。
                throw new BusinessException(502, injected);
            }
            byte[] seeded = mockArchives.get(key);
            return seeded != null ? seeded : mockArchiveZip();
        }
        String r = (ref == null || ref.isBlank()) ? gitHubConfig.getDefaultBranch() : ref;
        String url = base() + "/repos/" + repoPath(repoRef) + "/zipball/" + enc(r);
        return callBytes(url, token);
    }

    // ---------- 只读辅助（供幂等回读与索引指纹使用） ----------

    /** 读分支头 commit（不存在返回 {@code exists=false}）。 */
    public GitLabApiClient.BranchInfo getBranch(String repoRef, String branchName, String token) {
        if (isMock()) {
            Map<String, GitLabApiClient.BranchInfo> m = mockBranches.get(repoRef);
            GitLabApiClient.BranchInfo info = m == null ? null : m.get(branchName);
            record("getBranch " + repoRef + " " + branchName);
            return info == null
                    ? new GitLabApiClient.BranchInfo(false, branchName, null)
                    : info;
        }
        String sha = readRefSha(repoRef, branchName, token);
        return new GitLabApiClient.BranchInfo(sha != null, branchName, sha);
    }

    /**
     * 两个 ref 之间的文件差异（{@code GET /repos/{owner}/{repo}/compare/{base}...{head}}）。
     *
     * <p><b>为什么回查要用它</b>：GitLab 侧同一改动（见 {@code GitLabApiClient#compare}）——
     * 单 commit 的 diff 不等于「分支相对基线有交付」，在默认分支上回查必须判不通过。</p>
     *
     * <p><b>不加分页</b>：GitHub 的 compare 直接在 {@code files[]} 里给全量（超过 300 个文件时上游会截断），
     * 回查只用它判「有没有差异」，截断不影响判定；若将来要精确计数，需另调 commits/{sha} 的 stats。</p>
     *
     * <p>读失败返回 {@link GitLabApiClient.CompareInfo#unknown}，由调用方判「不通过 + 原因」。</p>
     *
     * @param repoRef GitHub 仓库全名 {@code owner/repo}
     * @param base    基线 sha
     * @param head    分支 head sha
     * @param token   PAT
     */
    public GitLabApiClient.CompareInfo compare(String repoRef, String base, String head, String token) {
        if (isMock()) {
            record("compare " + repoRef + " " + base + "..." + head);
            String key = compareKey(repoRef, base, head);
            String injected = mockCompareErrors.get(key);
            if (injected != null) {
                return GitLabApiClient.CompareInfo.unknown(base, head, injected);
            }
            GitLabApiClient.CompareInfo seeded = mockCompares.get(key);
            if (seeded == null) {
                // 没播种 → 未知（不默认成「没有差异」，理由同 GitLab 侧）
                return GitLabApiClient.CompareInfo.unknown(base, head,
                        "Mock 未播种该比较（" + base + "..." + head
                                + "）：请用 simulateMockCompare / simulateMockCompareFailure 显式给出结论");
            }
            if (seeded.ancestry() == AncestryState.UNKNOWN) {
                // 差异播种了、祖先关系没播种 → 祖先关系只能是「未知」。
                // 这里留一条可被断言检索的提示，避免有人以为「compare 过了就是后代」。
                record("compare " + repoRef + " " + base + "..." + head
                        + " ancestry=UNKNOWN（未播种：请用 simulateMockAncestry 显式给出）");
            }
            return seeded;
        }
        String url = base() + "/repos/" + repoPath(repoRef) + "/compare/"
                + enc(String.valueOf(base)) + "..." + enc(String.valueOf(head));
        try {
            JsonNode node = call("GET", url, null, token, false);
            List<String> changed = new ArrayList<>();
            if (node != null && node.path("files").isArray()) {
                for (JsonNode f : node.path("files")) {
                    String name = f.path("filename").asText("");
                    if (!name.isBlank()) {
                        changed.add(name);
                    }
                }
            }
            // status 是 E4 的**唯一**合法依据：它由平台回答「head 相对 base 处在哪一侧」，
            // 而 files[] 只回答「两点之间有哪些差异」，与方向无关。
            //
            // 截断：GitHub 的 compare 在 files[] 超过 300 条时由上游裁掉，且不告诉你总数。
            // 恰好 300 时无法区分"正好 300"与"超过 300"——所以按"可能被截断"处理，
            // 把不完整这件事带出去（P7 的差额清单宁可不完整，也不能看起来完整却是错的）。
            boolean truncated = compareTruncated(changed.size());
            return new GitLabApiClient.CompareInfo(changed, null, base, head,
                    ancestryOfStatus(node == null ? null : node.path("status").asText(null)), truncated);
        } catch (RuntimeException e) {
            log.warn("GitHub compare 失败（按未知处理，不当作 0）：{} {}", url, e.getMessage());
            return GitLabApiClient.CompareInfo.unknown(base, head, e.getMessage());
        }
    }

    /**
     * GitHub compare 的 {@code status} → 祖先关系。
     *
     * <p>{@code status} 描述的是「head 相对 base 的位置」：</p>
     * <ul>
     *   <li>{@code ahead}：head 在 base 之后（head 是后代）→ {@link AncestryState#DESCENDANT}；</li>
     *   <li>{@code behind}：head 在 base 之前 → 明确不是后代；</li>
     *   <li>{@code diverged}：两条线分叉，head 不是 base 的后代；</li>
     *   <li>{@code identical}：同一个提交，谈不上先后。</li>
     * </ul>
     * <p>缺失或无法识别的取值一律 {@link AncestryState#UNKNOWN}——<b>不默认成 DESCENDANT</b>：
     * 那会把一次字段缺失变成一个「报告在后」的断言。</p>
     *
     * @param status 响应里的 {@code status}（可空）
     * @return 祖先关系（永不为 null）
     */
    static AncestryState ancestryOfStatus(String status) {
        if (status == null) {
            return AncestryState.UNKNOWN;
        }
        return switch (status.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "ahead" -> AncestryState.DESCENDANT;
            case "behind", "diverged" -> AncestryState.NOT_DESCENDANT;
            case "identical" -> AncestryState.SAME_COMMIT;
            default -> AncestryState.UNKNOWN;
        };
    }

    /** Mock compare 的键：仓库 + base + head。 */
    private String compareKey(String repoRef, String base, String head) {
        return repoRef + "|" + base + "|" + head;
    }

    /**
     * Mock：登记一次「base → head 有这些文件差异」的比较结果。
     *
     * @param repoRef      GitHub 仓库全名
     * @param base         基线 sha
     * @param head         分支 head sha
     * @param changedFiles 差异文件路径（空列表 = 确实没有差异）
     */
    public void simulateMockCompare(String repoRef, String base, String head, List<String> changedFiles) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        List<String> changed = changedFiles == null ? List.of() : changedFiles;
        mockCompares.put(compareKey(repoRef, base, head),
                new GitLabApiClient.CompareInfo(changed, null, base, head));
    }

    /**
     * Mock：按<b>上游原样的 {@code status} 字符串</b>播种一次 compare（最贴近真实的一条路）。
     *
     * <p>为什么要有它：如果测试直接播种 {@link AncestryState}，{@code status → 祖先关系}
     * 那段映射就永远没被端到端走过——映射写错了，整条 E4 链路照样"绿"，只是全绿在错的地方。
     * 用这个入口播种，映射就必然被执行。</p>
     *
     * @param repoRef      GitHub 仓库全名
     * @param base         基线 sha
     * @param head         分支 head sha
     * @param changedFiles 差异文件路径（可为空列表）
     * @param status       上游 {@code status}（{@code ahead}/{@code behind}/{@code diverged}/{@code identical}，其它按未知）
     */
    public void simulateMockStatus(String repoRef, String base, String head,
                                   List<String> changedFiles, String status) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        List<String> changed = changedFiles == null ? List.of() : changedFiles;
        mockCompares.put(compareKey(repoRef, base, head),
                new GitLabApiClient.CompareInfo(changed, null, base, head, ancestryOfStatus(status)));
    }

    /**
     * Mock：播种一次 compare 的<b>祖先关系</b>（E4 用，等价于上游返回的 {@code status}）。
     *
     * <p>为什么和 {@link #simulateMockCompare} 分开：差异与方向是两件事，测试也要能分别构造。
     * 特别是「差异 100 个文件但方向未知」这个反例（设计 §4.2 禁止 1 的守门员），
     * 只有分开播种才写得出来。</p>
     *
     * @param repoRef      GitHub 仓库全名
     * @param base         基线 sha
     * @param head         分支 head sha
     * @param changedFiles 差异文件路径（可为空列表）
     * @param state        祖先关系（{@code null} 视为 UNKNOWN）
     */
    public void simulateMockAncestry(String repoRef, String base, String head,
                                     List<String> changedFiles, AncestryState state) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        List<String> changed = changedFiles == null ? List.of() : changedFiles;
        mockCompares.put(compareKey(repoRef, base, head),
                new GitLabApiClient.CompareInfo(changed, null, base, head,
                        state == null ? AncestryState.UNKNOWN : state));
    }

    /**
     * Mock：让某次 compare 读失败（模拟上游 500）。
     *
     * @param repoRef GitHub 仓库全名
     * @param base    基线 sha
     * @param head    分支 head sha
     * @param error   失败原因（会进 reason）
     */
    public void simulateMockCompareFailure(String repoRef, String base, String head, String error) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        mockCompareErrors.put(compareKey(repoRef, base, head),
                error == null || error.isBlank() ? "模拟 compare 失败" : error);
    }

    /**
     * Mock：播种某次归档读取的结果（E3 的代码树对账，V40）。
     *
     * @param repoRef GitHub 仓库全名
     * @param ref     ref/sha
     * @param archive zip 字节
     */
    public void simulateMockArchive(String repoRef, String ref, byte[] archive) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        mockArchives.put(repoRef + "@" + (ref == null ? "" : ref), archive);
    }

    /**
     * Mock：让某次归档读取失败（模拟上游 500）。
     *
     * @param repoRef GitHub 仓库全名
     * @param ref     ref/sha
     * @param error   失败原因（会进说明）
     */
    public void simulateMockArchiveFailure(String repoRef, String ref, String error) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        mockArchiveErrors.put(repoRef + "@" + (ref == null ? "" : ref),
                error == null || error.isBlank() ? "模拟归档读取失败" : error);
    }

    /**
     * Mock：播种一个 PR（状态 + 描述 + head 分支），供模式B 认领回查用例使用。
     *
     * @param repoRef      GitHub 仓库全名
     * @param number       PR 号
     * @param state        {@code open} / {@code closed} / {@code merged}
     * @param body         描述
     * @param sourceBranch head 分支（不需要时传 null）
     */
    public void simulateMockPull(String repoRef, String number, String state, String body, String sourceBranch) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        String key = repoRef + "#" + number;
        mockPulls.put(key, new GitLabApiClient.MrInfo(true, number,
                endpoint() + "/" + repoRef + "/pull/" + number, state == null ? "open" : state));
        mockPullBodies.put(key, body == null ? "" : body);
        if (sourceBranch != null) {
            mockPullHeads.put(key, sourceBranch);
        }
    }

    /**
     * Mock：播种一个 PR 的 review 事件序列（按时间升序）。
     *
     * <p>用它才能验证「旧 approve 不会一直有效」：播种 {@code APPROVED → CHANGES_REQUESTED}
     * 就必须判未通过。</p>
     *
     * @param repoRef GitHub 仓库全名
     * @param number  PR 号
     * @param reviews review 事件（按时间升序）
     */
    public void simulateMockReviews(String repoRef, String number, List<Review> reviews) {
        if (!isMock()) {
            throw BusinessException.conflict("非 Mock 模式不可使用模拟钩子");
        }
        mockReviews.put(repoRef + "#" + number, reviews == null ? List.of() : List.copyOf(reviews));
    }

    /** Mock：便捷播种一条 review。 */
    public void simulateMockReview(String repoRef, String number, String login, String state, String submittedAt) {
        simulateMockReviews(repoRef, number, List.of(new Review(login, state, submittedAt)));
    }

    /** PR 描述快照（Mock 模式断言「回填写了什么」用；非 mock 返回 null）。 */
    public String mockPullDescription(String repoRef, String number) {
        return isMock() ? mockPullBodies.get(repoRef + "#" + number) : null;
    }

    /**
     * 查询 commit（{@code GET /repos/{owner}/{repo}/commits/{sha}}）。
     *
     * <p><b>这是模式B 在 GitHub 上能用的前提</b>：{@code GitLabSyncService.verifyBranchAndCommit}
     * 的放行判定是 {@code branchExists && commitExists && changedFileCount > 0}，
     * 该能力缺失时 {@code commitExists} 恒为 false——链路只会一直阻断。</p>
     *
     * <p><b>为什么 404 不抛错而 401/403、5xx 要抛</b>：404 的语义是「这个 commit 不存在」，
     * 那是回查的<b>正常结论</b>，应当落成 {@code exists=false} 让上层照常判不过；
     * 而鉴权失败与上游故障的语义是「查不了」，把「查不了」降级成「查过了，不存在」
     * 就是用一次鉴权事故伪造一个业务结论。两者必须分开。</p>
     *
     * <p><b>changedFileCount 的口径</b>：取 {@code files[]} 的条数。GitHub 该字段默认最多返回
     * 300 个文件，超过时数值会偏小——但回查只用它判「是否非空 diff」（{@code > 0}），
     * 截断不影响判定；若将来要精确计数，需改调
     * {@code GET /repos/{o}/{r}/commits/{sha}} 的 {@code stats.total} 或 compare 接口。</p>
     *
     * @param repoRef GitHub 仓库全名 {@code owner/repo}
     * @param sha     要查的 commit sha
     */
    public GitLabApiClient.CommitInfo getCommit(String repoRef, String sha, String token) {
        if (isMock()) {
            GitLabApiClient.CommitInfo info = sha == null ? null : mockCommits.get(commitKey(repoRef, sha));
            record("getCommit " + repoRef + " " + sha);
            return info == null
                    ? new GitLabApiClient.CommitInfo(false, sha, null, null, null, null, null, 0, List.of())
                    : info;
        }
        String url = base() + "/repos/" + repoPath(repoRef) + "/commits/" + enc(String.valueOf(sha));
        // quiet=false：401/403 与 5xx 必须抛（见方法 javadoc）；404 单独捕获成 exists=false。
        JsonNode node;
        try {
            node = call("GET", url, null, token, false);
        } catch (BusinessException e) {
            if (e.getCode() == 404) {
                return new GitLabApiClient.CommitInfo(false, sha, null, null, null, null, null, 0, List.of());
            }
            throw e;
        }
        if (node == null) {
            return new GitLabApiClient.CommitInfo(false, sha, null, null, null, null, null, 0, List.of());
        }
        List<String> changed = new ArrayList<>();
        JsonNode files = node.path("files");
        if (files.isArray()) {
            for (JsonNode f : files) {
                changed.add(f.path("filename").asText(""));
            }
        }
        List<String> parents = new ArrayList<>();
        JsonNode parentsNode = node.path("parents");
        if (parentsNode.isArray()) {
            for (JsonNode p : parentsNode) {
                parents.add(p.path("sha").asText(""));
            }
        }
        JsonNode commit = node.path("commit");
        return new GitLabApiClient.CommitInfo(true, node.path("sha").asText(sha),
                commit.path("author").path("name").asText(null),
                commit.path("author").path("email").asText(null),
                commit.path("committer").path("name").asText(null),
                commit.path("committer").path("email").asText(null),
                commit.path("message").asText(null), changed.size(), changed, parents);
    }

    /**
     * 读取<b>某个 ref 上某个文件的完整内容</b>（恢复任务核对内容哈希用）。
     *
     * <p>GitLab 侧用 {@code repository/files/:path/raw}，GitHub 侧用 Contents API 的
     * {@code Accept: application/vnd.github.raw}——同为「拿原始内容」语义，故两侧方法名统一。</p>
     *
     * <p><b>为什么不用 {@code getCommit} 的 files[]</b>：那里只有路径和 patch，
     * 且大文件会被上游省略。恢复任务要证明的是「分支上的内容与我要提交的逐字节相同」，
     * 只有原始内容能给出这个保证；哈希算在拿到的原文上，不能算在 diff 上。</p>
     *
     * @return 文件内容；文件在该 ref 上不存在时返回 {@code null}（与「调用失败」区分开）
     */
    public String getFileContent(String repoRef, String filePath, String ref, String token) {
        if (isMock()) {
            Map<String, String> files = mockRefFiles.get(refKey(repoRef, ref));
            record("getFileContent " + repoRef + " " + ref + " " + filePath);
            return files == null ? null : files.get(filePath);
        }
        String url = base() + "/repos/" + repoPath(repoRef) + "/contents/" + encodePath(filePath)
                + "?ref=" + enc(ref);
        HttpUrl parsed = HttpUrl.parse(url);
        Request.Builder rb = new Request.Builder().url(Objects.requireNonNull(parsed, "非法 GitHub URL"))
                .header("Accept", "application/vnd.github.raw")
                .header("X-GitHub-Api-Version", "2022-11-28");
        if (token != null && !token.isBlank()) {
            rb.header("Authorization", "Bearer " + token);
        }
        try (Response resp = http().newCall(rb.build()).execute()) {
            if (resp.code() == 404) {
                return null;
            }
            if (!resp.isSuccessful() || resp.body() == null) {
                throw new BusinessException(mapStatus(resp.code()),
                        "GitHub 读取文件内容失败（HTTP " + resp.code() + "）：" + repoRef + " " + filePath);
            }
            return resp.body().string();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("GitHub 读取文件内容异常 {} {}@{}", repoRef, filePath, ref, e);
            throw new BusinessException(500, "GitHub 读取文件内容失败：" + e.getMessage());
        }
    }

    /** 调用记录快照（Mock 模式断言用）。 */
    public List<String> callLog() {
        synchronized (callLog) {
            return new ArrayList<>(callLog);
        }
    }

    /** 清空 Mock 状态。 */
    public void resetMock() {
        mockCommits.clear();
        mockBranches.clear();
        mockPrSeq.clear();
        mockPulls.clear();
        mockPullHeads.clear();
        mockRefFiles.clear();
        synchronized (callLog) {
            callLog.clear();
        }
    }

    // ---------- 内部：HTTP ----------

    private String readRefSha(String repoRef, String ref, String token) {
        JsonNode node = call("GET", base() + "/repos/" + repoPath(repoRef) + "/git/ref/heads/" + enc(ref),
                null, token, true);
        return node == null ? null : node.path("object").path("sha").asText(null);
    }

    private String readTreeSha(String repoRef, String commitSha, String token) {
        JsonNode node = call("GET", base() + "/repos/" + repoPath(repoRef) + "/git/commits/" + enc(commitSha),
                null, token, true);
        return node == null ? null : node.path("tree").path("sha").asText(null);
    }

    private String endpoint() {
        String e = gitHubConfig.getEndpoint();
        return (e == null || e.isBlank()) ? "https://api.github.com" : trimTrailingSlash(e);
    }

    private String base() {
        return endpoint();
    }

    /** {@code owner/repo} → URL 路径段（保留斜杠语义，故不整体 encode）。 */
    private String repoPath(String repoRef) {
        if (repoRef == null || repoRef.isBlank()) {
            throw BusinessException.badRequest("GitHub 仓库标识不能为空（需 owner/repo）");
        }
        String[] parts = repoRef.split("/");
        if (parts.length != 2) {
            throw BusinessException.badRequest("GitHub 仓库标识须为 owner/repo 形式：" + repoRef);
        }
        return enc(parts[0]) + "/" + enc(parts[1]);
    }

    /**
     * @param quiet 是否允许「非 2xx 返回 null」而不是抛异常。读取类与幂等回读用 true，
     *              写入类（建树/建 commit）用 false —— 写失败不能悄悄当成功。
     */
    private JsonNode call(String method, String url, String json, String token, boolean quiet) {
        try (Response resp = exec(method, url, json, token)) {
            String body = resp.body() == null ? "" : resp.body().string();
            if (!resp.isSuccessful()) {
                // 只记 method/url/状态码与响应体，绝不记 Authorization 头 —— 凭据不得进日志。
                log.warn("GitHub 调用失败 {} {} → {} {}", method, url, resp.code(), brief(body));
                if (quiet) {
                    return null;
                }
                throw new UpstreamHttpException(mapStatus(resp.code()), resp.code(),
                        "GitHub 调用失败（HTTP " + resp.code() + "）：" + method + " " + url);
            }
            return body.isBlank() ? mapper.createObjectNode() : mapper.readTree(body);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("GitHub 调用异常 {} {}", method, url, e);
            throw new BusinessException(500, "GitHub 调用失败：" + e.getMessage());
        }
    }

    private byte[] callBytes(String url, String token) {
        try (Response resp = exec("GET", url, token)) {
            if (!resp.isSuccessful() || resp.body() == null) {
                throw BusinessException.notFound("GitHub 归档获取失败（HTTP " + resp.code() + "）：" + url);
            }
            return resp.body().bytes();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("GitHub 归档获取异常 {}", url, e);
            throw new BusinessException(500, "GitHub 归档获取失败：" + e.getMessage());
        }
    }

    private static int mapStatus(int status) {
        return switch (status) {
            case 401, 403 -> 403;
            case 404 -> 404;
            case 409, 422 -> 409;
            default -> 500;
        };
    }

    private static String brief(String body) {
        if (body == null) {
            return "";
        }
        String s = body.replaceAll("\\s+", " ").trim();
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }

    private Response exec(String method, String url, String json, String token) {
        HttpUrl parsed = Objects.requireNonNull(HttpUrl.parse(url), "非法 GitHub URL");
        Request.Builder rb = new Request.Builder().url(parsed)
                .header("Accept", ACCEPT)
                .header("X-GitHub-Api-Version", gitHubConfig.getApiVersion());
        if (token != null && !token.isBlank()) {
            // GitHub 接受 Bearer <token>（classic / fine-grained 均可）
            rb.header("Authorization", "Bearer " + token);
        }
        RequestBody body = json == null ? null : RequestBody.create(json, JSON);
        if ("POST".equals(method)) {
            rb.post(body == null ? RequestBody.create("", JSON) : body);
        } else if ("PATCH".equals(method)) {
            rb.patch(body == null ? RequestBody.create("", JSON) : body);
        } else if ("PUT".equals(method)) {
            rb.put(body == null ? RequestBody.create("", JSON) : body);
        } else {
            rb.get();
        }
        try {
            return http().newCall(rb.build()).execute();
        } catch (Exception e) {
            throw new BusinessException(500, "GitHub 网络调用失败：" + e.getMessage());
        }
    }

    private Response exec(String method, String url, String token) {
        return exec(method, url, null, token);
    }

    private OkHttpClient http() {
        OkHttpClient c = httpClient;
        if (c == null) {
            synchronized (this) {
                c = httpClient;
                if (c == null) {
                    int timeout = gitHubConfig.getTimeoutSeconds() > 0 ? gitHubConfig.getTimeoutSeconds() : 30;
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

    /** 路径编码：逐段 encode，保留 {@code /}——整体编码会把路径分隔符也吞掉。 */
    private String encodePath(String filePath) {
        String p = filePath == null ? "" : filePath.replace('\\', '/');
        StringBuilder sb = new StringBuilder();
        for (String seg : p.split("/")) {
            if (seg.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(enc(seg));
        }
        return sb.toString();
    }

    private String refKey(String repoRef, String ref) {
        return repoRef + "|" + ref;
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

    private String commitKey(String repoRef, String sha) {
        return repoRef + "@" + sha;
    }

    private void record(String entry) {
        synchronized (callLog) {
            callLog.add(entry);
        }
    }

    /** Mock 用的确定性伪 SHA（不冒充真实 commit，仅用于离线链路可跑通）。 */
    private String pseudoSha(String seed) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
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

    /** Mock 归档（离线索引解包用；结构带一层目录前缀，与真实 zipball 一致）。 */
    private byte[] mockArchiveZip() {
        String[][] files = {
                {"README.md", "# github-mock-repo\nGitHub 侧 Mock 归档\n"},
                {"src/main/java/com/bank/demo/DemoApplication.java",
                        "package com.bank.demo;\n\npublic class DemoApplication {\n}\n"}};
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (ZipOutputStream zos = new ZipOutputStream(bos)) {
                for (String[] f : files) {
                    zos.putNextEntry(new ZipEntry("mock-github-archive/" + f[0]));
                    zos.write(f[1].getBytes(StandardCharsets.UTF_8));
                    zos.closeEntry();
                }
            }
            return bos.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("构造样例归档失败: " + e.getMessage(), e);
        }
    }

    // ---------- TODO（本轮不做，别当已完成） ----------
    // 1. GitHub Webhook：必须校验 X-Hub-Signature-256（HMAC-SHA256，secret 来自环境变量），
    //    未配置 secret 时按 fail-closed 拒绝所有回调（与 GitLab 侧 webhookSecret 同一纪律）。
    // 2. approve / 审批回查：GitHub 无 approve 端点，需从 reviews 推导，且语义与 GitLab 的
    //    required approvals 不同 —— 属于产品口径问题，不在本轮「适配层」范围内。
}
