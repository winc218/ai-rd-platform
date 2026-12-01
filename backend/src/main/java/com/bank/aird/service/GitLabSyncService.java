package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoMemoryChangeLog;
import com.bank.aird.entity.User;
import com.bank.aird.enums.ChangeSource;
import com.bank.aird.infra.CommitPublisher;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.infra.UpstreamHttpException;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.identity.CommitIdentity;
import com.bank.aird.service.identity.PushCredential;
import com.bank.aird.service.identity.RepoReadTokenResolver;
import com.bank.aird.service.repo.RepoIndexService;
import com.bank.aird.service.codegen.PathNorm;
import com.bank.aird.service.repo.RepoService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 代码托管集成服务（对齐 07 §4.1 / §4.2 / §5.3）。
 *
 * <p>能力清单：建分支 / 提交产物 / 建 MR / 状态回查 / 分支与 commit 查询 / webhook 监听。
 * 凭据经 {@code credentialRef} 解析（**库中不存明文 token**）。</p>
 *
 * <p><b>多托管平台路由</b>：由 {@code repo.provider} 决定走 GitLab 还是 GitHub，而不是全局开关。
 * 一个平台要接哪些能力由该平台的协议决定，不能假设两边等价：</p>
 * <ul>
 *   <li><b>GITLAB（存量默认）</b>：全部能力可用，行为与引入 provider 之前<b>逐字节一致</b>。</li>
 *   <li><b>GITHUB</b>：本轮只接建分支 / 提交 / 建 MR / 拉源码包四件事（见 {@link GitHubApiClient}）。
 *       其余能力（MR approve 回查、MR 描述回填、commit 身份回查、用户与邮箱映射、webhook）
 *       <b>明确拒绝并说明未支持</b>，绝不返回「看起来正常」的空结果——把「没查到」当成
 *       「已通过」会直接变成放行漏洞（fail-closed）。</li>
 * </ul>
 */
@Service
public class GitLabSyncService {

    /** 托管平台标识（与 {@code repo.provider} 同值口径）。 */
    public static final String PROVIDER_GITLAB = "GITLAB";
    public static final String PROVIDER_GITHUB = "GITHUB";

    private static final Logger log = LoggerFactory.getLogger(GitLabSyncService.class);

    private final GitLabApiClient gitLabApiClient;
    private final GitHubApiClient gitHubApiClient;
    private final CommitPublisher commitPublisher;
    private final RepoService repoService;
    private final RepoIndexService repoIndexService;
    private final UserRepository userRepository;
    private final com.bank.aird.repository.RepoRepository repoRepository;
    private final GitLabConfig gitLabConfig;
    private final RepoReadTokenResolver readTokenResolver;

    public GitLabSyncService(GitLabApiClient gitLabApiClient,
                             GitHubApiClient gitHubApiClient,
                             CommitPublisher commitPublisher,
                             RepoService repoService,
                             RepoIndexService repoIndexService,
                             UserRepository userRepository,
                             com.bank.aird.repository.RepoRepository repoRepository,
                             GitLabConfig gitLabConfig,
                             RepoReadTokenResolver readTokenResolver) {
        this.gitLabApiClient = gitLabApiClient;
        this.gitHubApiClient = gitHubApiClient;
        this.commitPublisher = commitPublisher;
        this.repoService = repoService;
        this.repoIndexService = repoIndexService;
        this.userRepository = userRepository;
        this.repoRepository = repoRepository;
        this.gitLabConfig = gitLabConfig;
        this.readTokenResolver = readTokenResolver;
    }

    // ---------- 能力：建分支 / 提交 / 建 MR ----------

    public GitLabApiClient.BranchInfo createBranch(Long repoId, String branchName, String fromRef) {
        Repo repo = repoService.getOrThrow(repoId);
        String base = (fromRef == null || fromRef.isBlank()) ? repo.getDefaultBranch() : fromRef;
        if (isGitHub(repo)) {
            return gitHubApiClient.createBranch(projectRef(repo), branchName, base, resolveToken(repo));
        }
        return gitLabApiClient.createBranch(projectRef(repo), branchName, base, resolveToken(repo));
    }

    public CommitPublisher.CommitResult commitFiles(Long repoId, String branchName,
                                                    List<CommitPublisher.FileBlob> files,
                                                    String message, CommitPublisher.GitAuthor author) {
        Repo repo = repoService.getOrThrow(repoId);
        if (isGitHub(repo)) {
            return gitHubApiClient.commitFiles(projectRef(repo), branchName, message, files, author,
                    resolveToken(repo));
        }
        return commitPublisher.commitFiles(projectRef(repo), branchName, message, files, author,
                resolveToken(repo));
    }

    /**
     * 带<b>提交身份 + push 凭据</b>的提交重载（对齐 07 §16.3.3 路径A / §16.7.1）。
     *
     * <p><b>路径A（默认主路径）</b>：{@code pushCredential} = 牵头人本人 PAT/OAuth → 走 OkHttp 调 GitLab
     * Commits API，鉴权头 {@code PRIVATE-TOKEN} = 本人凭据 → <b>push 账号 = 牵头人本人</b>，GitLab 将
     * committer 设为执行 API 调用的用户（即牵头人），author 由入参指定（亦为牵头人）→
     * <b>push 账号 = author = committer = 牵头人</b>，天然合规、无需 JGit、无特例授权。</p>
     *
     * <p>凭据明文仅在调用瞬间存在于内存，调用方应在 finally 中 {@link PushCredential#clearSecret()} 清零。</p>
     *
     * @param identity       提交身份（author=committer=牵头人）
     * @param pushCredential push 凭据（路径A=本人凭据；路径B/C 可为 {@code null} → 回退平台默认 token）
     */
    public CommitPublisher.CommitResult commitFiles(Long repoId, String branchName,
                                                    List<CommitPublisher.FileBlob> files,
                                                    String message, CommitIdentity identity,
                                                    PushCredential pushCredential) {
        Repo repo = repoService.getOrThrow(repoId);
        String token = (pushCredential != null && pushCredential.hasSecret())
                ? pushCredential.secret() : resolveToken(repo);
        CommitPublisher.GitAuthor author = identity == null ? null
                : new CommitPublisher.GitAuthor(identity.name(), identity.email());
        if (isGitHub(repo)) {
            return gitHubApiClient.commitFiles(projectRef(repo), branchName, message, files, author, token);
        }
        return commitPublisher.commitFiles(projectRef(repo), branchName, message, files, author, token);
    }

    public GitLabApiClient.MrInfo createMergeRequest(Long repoId, String source, String target,
                                                     String title, String description) {
        Repo repo = repoService.getOrThrow(repoId);
        String targetBranch = (target == null || target.isBlank()) ? repo.getDefaultBranch() : target;
        if (isGitHub(repo)) {
            return gitHubApiClient.createMergeRequest(projectRef(repo), source, targetBranch, title,
                    description, resolveToken(repo));
        }
        return gitLabApiClient.createMergeRequest(projectRef(repo), source, targetBranch, title, description,
                resolveToken(repo));
    }

    /**
     * MR approve 状态回查（CE 无 required approvals，仅作认领感知，§16.6）。
     *
     * <p><b>按平台分派</b>：GitLab 走 {@code approvals}；GitHub 没有"状态位"，
     * 只有一串 review 事件，判定口径见
     * {@link GitHubApiClient#getMrApprovals(String, String, String)}。</p>
     */
    public GitLabApiClient.ApprovalsInfo getMrApprovals(Long repoId, String mrIid) {
        Repo repo = repoService.getOrThrow(repoId);
        if (isGitHub(repo)) {
            return gitHubApiClient.getMrApprovals(projectRef(repo), mrIid, resolveToken(repo));
        }
        return gitLabApiClient.getMrApprovals(projectRef(repo), mrIid, resolveToken(repo));
    }

    /**
     * MR 评审意见（discussions）拉取（P0-3，<b>只读</b>）。
     *
     * <p><b>为什么必须走这里而不是让新服务直接持有 {@link GitLabApiClient}</b>：
     * "仓库 → 项目引用"、"凭据怎么取"、"provider 怎么分派"三件事全平台只应有一处实现
     * （{@link #resolveToken} / {@link #projectRef}）。新服务自己再写一份，
     * 今天两份一样、明天一定分叉——分叉的那次表现是"手工同步拿不到 token，于是永远 0 条"。</p>
     *
     * <p><b>GitHub 仓库显式拒绝（400），不返空列表</b>：本版只有 GitLab 实现。
     * 返回空列表会让页面显示"该仓库上没有评审意见"——那是一句<b>假话</b>，
     * 与"这个能力还没接"是两件事。宁可让人看到明确的未支持说明（PRD §八-7）。</p>
     *
     * @param repoId 平台仓库 id
     * @param mrIid  MR iid
     * @return 解析后的意见与计数（不落库，落库由调用方负责）
     */
    public GitLabApiClient.DiscussionsResult listMergeRequestDiscussions(Long repoId, String mrIid) {
        Repo repo = repoService.getOrThrow(repoId);
        if (isGitHub(repo)) {
            throw new BusinessException(400, "该仓库托管在 GitHub；本版只回流 GitLab MR 评审意见");
        }
        return gitLabApiClient.getMergeRequestDiscussions(projectRef(repo), mrIid, resolveToken(repo));
    }

    /**
     * 回查 MR 的 approve 状态（认领感知唯一依据，对齐 07 §18.4 / §16.7.2）。
     *
     * <p>CE 14.10.5：{@code GET /projects/:id/merge_requests/:iid/approvals} 可回查 {@code approved} 状态，
     * 但<b>无 required approvals</b>（approve 不阻止合并）——平台以此结果作为认领放行依据。</p>
     *
     * <p><b>GitHub 的语义差异（不是"换个接口"那么轻）</b>：GitLab 的 approve 是可撤销的<b>状态位</b>，
     * GitHub 只有 review <b>事件流</b>。平台在 GitHub 上的口径是
     * 「按 reviewer 取各自最新一条 review，最新是 {@code APPROVED} 才算 approve；
     * 任一 reviewer 最新一条是 {@code CHANGES_REQUESTED} 则整体不通过」。
     * 于是——旧 approve 不会因为"曾经点过"而一直有效（这正是判据要求的那条），
     * 而"撤销 approve"在 GitHub 上表现为后续的 {@code CHANGES_REQUESTED} / {@code DISMISSED}，
     * 会自然覆盖掉那条 APPROVED。详见 {@link GitHubApiClient#getMrApprovals(String, String, String)}。</p>
     *
     * @return 回查结果（{@code supported=false} 表示无法读取 approval 状态）
     */
    public MrApprovalResult verifyMrApproval(Long repoId, String mrIid) {
        Repo repo = repoService.getOrThrow(repoId);
        if (mrIid == null || mrIid.isBlank()) {
            return new MrApprovalResult(false, false, "no_mr", List.of());
        }
        if (isGitHub(repo)) {
            GitLabApiClient.ApprovalsInfo gh = gitHubApiClient.getMrApprovals(
                    projectRef(repo), mrIid, resolveToken(repo));
            List<String> approvers = gh.approvedBy() == null ? List.of() : gh.approvedBy();
            return new MrApprovalResult(true, gh.approved(), gh.state(), approvers, githubApprovalNote(gh));
        }
        GitLabApiClient.ApprovalsInfo info =
                gitLabApiClient.getMrApprovals(projectRef(repo), mrIid, resolveToken(repo));
        List<String> approvers = info.approvedBy() == null ? List.of() : info.approvedBy();
        return new MrApprovalResult(true, info.approved(), info.state(), approvers);
    }

    /**
     * GitHub approve 结论的中文说明（给日志与用户看）。
     *
     * <p>「未 approve」有三个完全不同的原因，压成一句会把人引向错误动作：
     * 还没人评审（等人）、最新是 CHANGES_REQUESTED（等人改）、已经 APPROVED（可以放行）。
     * 这里只解释前两种。</p>
     */
    private static String githubApprovalNote(GitLabApiClient.ApprovalsInfo gh) {
        if (gh == null) {
            return null;
        }
        if (gh.approved()) {
            return null;
        }
        if ("changes_requested".equalsIgnoreCase(gh.state())) {
            return "最新 review 为 CHANGES_REQUESTED（按 reviewer 取各自最新一条，旧 approve 不生效）";
        }
        return "尚无有效的 APPROVED review（GitHub 以 review 事件判定，不存在可撤销的 approve 状态位）";
    }

    /** 获取 MR 的 approve 人账号列表（归属核对，对齐 07 §18.7）。 */
    public List<String> getMrApprovers(Long repoId, String mrIid) {
        return verifyMrApproval(repoId, mrIid).approvedBy();
    }

    /**
     * 获取 MR 状态（{@code opened}/{@code merged}/{@code closed}），用于「未认领却已合并」绕过检测（§18.8.2）。
     *
     * <p>GitHub 的 state 只有 {@code open}/{@code closed}，合并与否看 {@code merged} 位；
     * 客户端负责把它翻译成 {@code merged}——否则这道绕过检测在 GitHub 上永远看不到合并。</p>
     */
    public String getMrState(Long repoId, String mrIid) {
        if (mrIid == null || mrIid.isBlank()) {
            return "unknown";
        }
        Repo repo = repoService.getOrThrow(repoId);
        if (isGitHub(repo)) {
            GitLabApiClient.MrInfo info = gitHubApiClient.getMergeRequest(projectRef(repo), mrIid,
                    resolveToken(repo));
            return info.state() == null ? "unknown" : info.state();
        }
        GitLabApiClient.MrInfo info = gitLabApiClient.getMergeRequest(projectRef(repo), mrIid, resolveToken(repo));
        return info.state() == null ? "unknown" : info.state();
    }

    /**
     * 回填 {@code Reviewed-by}（MR 描述，模式A/B 认领完成后，对齐 07 §18.2）。
     *
     * <p>Mock 模式下基于描述快照模拟追加；真实模式为<b>覆盖式更新</b>（在既有描述后追加 Trailer）——
     * 因当前未缓存远端描述，此处以「认领标注段」构造新描述（best-effort）。</p>
     *
     * <p><b>GitHub 分支多两步</b>：① 先<b>读</b>现有 body（GitLab 那段只能从 mock 快照读，
     * 真实模式下是覆盖式写入，会把客户自己写的 PR 说明冲掉；GitHub 上既然有读接口，就先读再决定）；
     * ② <b>只在内容真的要变时才 PATCH</b>——回填不是幂等动作的替代品，重复 PATCH 会给 PR
     * 刷出无意义的通知。写操作用写路径凭据（{@link #resolveToken}，不含个人只读凭据）。</p>
     */
    public void backfillReviewedBy(Long repoId, String mrIid, String gitName, String gitEmail) {
        if (mrIid == null || mrIid.isBlank()) {
            return;
        }
        Repo repo = repoService.getOrThrow(repoId);
        String trailer = "Reviewed-by: " + (gitName == null ? "" : gitName)
                + (gitEmail == null || gitEmail.isBlank() ? "" : " <" + gitEmail + ">");
        if (isGitHub(repo)) {
            String token = resolveToken(repo);
            String existing = gitHubApiClient.getMergeRequestDescription(projectRef(repo), mrIid, token);
            String updated = withClaimSection(existing, trailer);
            if (updated.equals(existing == null ? "" : existing)) {
                // 已经回填过：再 PATCH 一次只会让描述越来越长，并给所有关注者刷一条通知
                log.info("Reviewed-by 已在 PR 描述中，跳过 PATCH：repoId={} pr={}", repoId, mrIid);
                return;
            }
            gitHubApiClient.updateMergeRequestDescription(projectRef(repo), mrIid, updated, token);
            log.info("回填 Reviewed-by（GitHub）：repoId={} pr={} trailer={}", repoId, mrIid, trailer);
            return;
        }
        // GitLab 分支保持原样（逐字不改）：它的 mock 快照在真实模式下为空，
        // 这里若也去读一遍，等于顺带改了既有链路的行为。
        String existing = gitLabApiClient.mockMrDescription(projectRef(repo), mrIid);
        String base = existing == null ? "" : existing;
        String desc = base + (base.isBlank() ? "" : "\n\n") + "## 认领\n" + trailer + "\n";
        gitLabApiClient.updateMergeRequestDescription(projectRef(repo), mrIid, desc,
                resolveToken(repo));
        log.info("回填 Reviewed-by：repoId={} mrIid={} trailer={}", repoId, mrIid, trailer);
    }

    /**
     * 在既有描述后追加「## 认领 / Reviewed-by」段；已经追加过就原样返回。
     *
     * <p>幂等判断放在<b>拼接之前</b>：只比对"要不要改"没有用，拼接本身会不断变长。</p>
     *
     * @param existing 现有描述（可空）
     * @param trailer  要写入的 trailer 行
     * @return 新描述（与 {@code existing} 相等表示无需写入）
     */
    static String withClaimSection(String existing, String trailer) {
        String base = existing == null ? "" : existing;
        if (base.contains(trailer)) {
            return base;
        }
        return base + (base.isBlank() ? "" : "\n\n") + "## 认领\n" + trailer + "\n";
    }

    /**
     * 更新 MR 描述（对齐 07 §8.1：MR 描述互带关联 MR 的第二次回填）。
     *
     * @param description 完整新描述（覆盖式）
     */
    public GitLabApiClient.MrInfo updateMergeRequestDescription(Long repoId, String mrIid, String description) {
        Repo repo = repoService.getOrThrow(repoId);
        if (isGitHub(repo)) {
            return gitHubApiClient.updateMergeRequestDescription(projectRef(repo), mrIid, description,
                    resolveToken(repo));
        }
        return gitLabApiClient.updateMergeRequestDescription(projectRef(repo), mrIid, description,
                resolveToken(repo));
    }

    // ---------- 能力：分支 / commit 查询 ----------

    /**
     * 读分支（写路径口径：仓库绑定凭据 → 平台全局 Token，<b>不含个人凭据</b>）。
     *
     * <p>回查（读路径）请用 {@link #getBranch(Repo, String, String)} 并显式传入经
     * {@code RepoReadTokenResolver} 解析过的 token——否则私有仓库会因匿名请求被判成「分支不存在」。</p>
     */
    public GitLabApiClient.BranchInfo getBranch(Long repoId, String branchName) {
        Repo repo = repoService.getOrThrow(repoId);
        return getBranch(repo, branchName, resolveToken(repo));
    }

    /**
     * 读分支（显式给 token）。
     *
     * @param repo       仓库（已解析，避免重复查库）
     * @param branchName 分支名
     * @param token      读凭据（可空：GitLab/GitHub 公共仓库可用匿名；私有仓库会 404）
     * @return 分支信息（不存在时 {@code exists=false}）
     */
    public GitLabApiClient.BranchInfo getBranch(Repo repo, String branchName, String token) {
        if (isGitHub(repo)) {
            return gitHubApiClient.getBranch(projectRef(repo), branchName, token);
        }
        return gitLabApiClient.getBranch(projectRef(repo), branchName, token);
    }

    /**
     * 两个 ref 之间的文件差异（{@code compare(from, to)}），按平台分派。
     *
     * @param repo  已解析的仓库
     * @param from  基线 sha
     * @param to    分支 head sha
     * @param token 读凭据
     * @return 差异结果；<b>读失败时为 known=false</b>（未知，不是 0）
     */
    public GitLabApiClient.CompareInfo compare(Repo repo, String from, String to, String token) {
        if (isGitHub(repo)) {
            return gitHubApiClient.compare(projectRef(repo), from, to, token);
        }
        return gitLabApiClient.compare(projectRef(repo), from, to, token);
    }

    /**
     * 判定「{@code head} 是不是 {@code base} 的严格后代」，按平台分派（E4 的唯一依据来源）。
     *
     * <p><b>为什么单独开一个入口而不是让调用方自己读 {@code compare().ancestry()}</b>：
     * 这里要做三件调用方容易漏掉的事——解析仓库、解析读凭据、把「平台不支持」与「这次没查到」分开。
     * 少做任何一件，E4 的结论就会变成「凭运气」。</p>
     *
     * <p><b>失败不抛</b>：与 {@code resolveBaseline} 同一个纪律——读取失败只能让「不知道方向」，
     * 不能让一次报告接收整体失败。返回 {@link AncestryState#UNKNOWN} 并在上层如实说明。</p>
     *
     * @param repoId       仓库
     * @param baseCommit   比较起点（代码提交）
     * @param headCommit   比较终点（报告所在提交）
     * @param actorUserId  当前操作人（用它自己的个人读凭据；可空）
     * @return 祖先关系（永不为 null）
     */
    public com.bank.aird.enums.AncestryState ancestry(Long repoId, String baseCommit, String headCommit,
                                                      Long actorUserId) {
        if (repoId == null || baseCommit == null || baseCommit.isBlank()
                || headCommit == null || headCommit.isBlank()) {
            return com.bank.aird.enums.AncestryState.UNKNOWN;
        }
        try {
            Repo repo = repoService.getOrThrow(repoId);
            RepoReadTokenResolver.ResolvedToken resolved = readTokenResolver.resolve(repo, actorUserId);
            return compare(repo, baseCommit, headCommit, resolved.token()).ancestry();
        } catch (RuntimeException e) {
            log.warn("祖先关系探测失败（repoId={} {}...{}）：{}——按未知处理，不推断方向",
                    repoId, shortSha(baseCommit), shortSha(headCommit), e.getMessage());
            return com.bank.aird.enums.AncestryState.UNKNOWN;
        }
    }

    /**
     * 记录任务基线：默认分支名 + 它<b>此刻</b>的 HEAD。
     *
     * <p><b>为什么要记下来而不是回查时现取</b>：回查要回答「这条分支相对<b>它切出来的那个点</b>
     * 有没有交付」。若回查时才取默认分支的 HEAD，中间 main 上任何一次合并都会把基线往前推，
     * 分支的差异凭空变大或变小——那等于用一个会移动的尺子量东西。</p>
     *
     * <p><b>失败不抛</b>：取基线是一次网络调用，它失败只该让「本任务没有基线」，
     * 不该让「创建代码生成任务」整个失败（把网络抖动升级成业务阻断）。返回的 {@code sha} 为 null，
     * 回查会走退化路径并在 reason 里写明「未记录基线」。</p>
     *
     * @param repoId      仓库
     * @param actorUserId 操作人（用来取读凭据；可空）
     * @return 基线（{@code ref} 一定有值，{@code sha} 可能为空）
     */
    public Baseline resolveBaseline(Long repoId, Long actorUserId) {
        Repo repo;
        try {
            repo = repoService.getOrThrow(repoId);
        } catch (RuntimeException e) {
            log.warn("记录回查基线失败（仓库 {} 读不到）：{}。本任务将没有基线，回查退化按提交变更数判定",
                    repoId, e.getMessage());
            return new Baseline(null, null);
        }
        String ref = repo.getDefaultBranch() == null || repo.getDefaultBranch().isBlank()
                ? "main" : repo.getDefaultBranch().trim();
        try {
            String token = readTokenResolver.resolve(repo, actorUserId).token();
            GitLabApiClient.BranchInfo branch = getBranch(repo, ref, token);
            if (!branch.exists() || branch.commitSha() == null || branch.commitSha().isBlank()) {
                log.warn("记录回查基线失败：仓库 {} 的默认分支 {} 读不到 HEAD（不存在或无权读取）。"
                        + "本任务将没有基线，回查退化按提交变更数判定", repoId, ref);
                return new Baseline(ref, null);
            }
            return new Baseline(ref, branch.commitSha());
        } catch (RuntimeException e) {
            log.warn("记录回查基线失败（仓库 {} 分支 {}）：{}。本任务将没有基线，回查退化按提交变更数判定",
                    repoId, ref, e.getMessage());
            return new Baseline(ref, null);
        }
    }

    /**
     * 回查基线。
     *
     * @param ref 默认分支名（可能为空：仓库都读不到时）
     * @param sha 该分支当时的 HEAD（可能为空：取不到）
     */
    public record Baseline(String ref, String sha) {
    }

    /**
     * 按源分支查是否已有 open 的 MR（两平台共用 {@link GitLabApiClient.MrInfo} 出参）。
     *
     * <p><b>为什么恢复路径必须先调它</b>：建 MR 不幂等。「上次建成功了、只是没等到响应」时
     * 不查再建，同一需求就会长出两条评审线，认领的人不知道哪条算数。
     * 所以顺序恒为「先查，查到就认领那个 iid；查不到才建」。</p>
     */
    public GitLabApiClient.MrInfo findOpenMrByBranch(Long repoId, String branchName) {
        Repo repo = repoService.getOrThrow(repoId);
        if (isGitHub(repo)) {
            return gitHubApiClient.findOpenMergeRequestByBranch(projectRef(repo), branchName,
                    resolveToken(repo));
        }
        return gitLabApiClient.findOpenMergeRequestByBranch(projectRef(repo), branchName,
                resolveToken(repo));
    }

    /**
     * 读取分支上某个文件的<b>完整内容</b>（恢复任务核对内容哈希用）。
     *
     * <p>{@code null} 表示该文件在分支上不存在。<b>这个返回值不能和「读失败」混为一谈</b>：
     * 调用失败会抛异常（401/403/5xx），只有确认不存在才是 {@code null}。
     * 把「读不了」当成「没有」会让恢复任务把一次其实成功的提交判成没提交。</p>
     */
    public String getFileContent(Long repoId, String branchName, String filePath) {
        return getFileContent(repoId, branchName, filePath, null);
    }

    /**
     * 读某个 ref 上某个文件的内容（<b>按操作人解析读凭据</b>）。
     *
     * <p><b>为什么要带 actorUserId</b>：私有仓库上，能不能读到这个文件取决于"用谁的钥匙"。
     * 导出补丁包要读<b>基线</b>上的同名文件来判断"新增还是修改"，读不到会退化成"按新增生成"——
     * 那样 {@code git apply} 会把仓库里的原文件整份覆盖掉且不报冲突。所以这里必须用操作人
     * 本人的读凭据（与「代码索引」「回查」同一套 {@code RepoReadTokenResolver}）。</p>
     *
     * @param repoId      仓库
     * @param ref         commit sha 或分支名
     * @param filePath    仓库内相对路径
     * @param actorUserId 操作人（可空：空则只有仓库绑定/全局 Token）
     * @return 文件内容；该 ref 上没有这个文件时返回 {@code null}（与"读失败"区分开）
     */
    public String getFileContent(Long repoId, String ref, String filePath, Long actorUserId) {
        Repo repo = repoService.getOrThrow(repoId);
        String token = readTokenResolver.resolve(repo, actorUserId).token();
        if (isGitHub(repo)) {
            return gitHubApiClient.getFileContent(projectRef(repo), filePath, ref, token);
        }
        return gitLabApiClient.getFileContent(projectRef(repo), filePath, ref, token);
    }

    /**
     * 查询 commit（两平台共用 {@link GitLabApiClient.CommitInfo} 出参）。
     *
     * <p><b>为什么必须共用同一个出参类型</b>：回查链路只有一条
     * （{@code verifyBranchAndCommit} → {@code passed = branchExists && commitExists && changedCount > 0}），
     * 若给 GitHub 另造一个并列类型，判定逻辑就要写两遍，两遍迟早会分叉。</p>
     *
     * <p><b>历史缺陷（本方法修复）</b>：GitHub 分支曾直接返回
     * {@code new CommitInfo(false, sha, null, ...)}，导致 {@code commitExists} 恒为 false、
     * 模式B 在 GitHub 仓库上<b>永远阻断</b>。fail-closed 本身没错，但功能等于不存在。</p>
     *
     * <p><b>失败语义仍是 fail-closed</b>：404 落 {@code exists=false}（commit 不存在是正常结论），
     * 401/403 与 5xx 由各客户端抛错——「查不了」不能被伪装成「查过了，不存在」。</p>
     */
    public GitLabApiClient.CommitInfo getCommit(Long repoId, String sha) {
        Repo repo = repoService.getOrThrow(repoId);
        return getCommit(repo, sha, resolveToken(repo));
    }

    /**
     * 查 commit（显式给 token，语义同 {@link #getBranch(Repo, String, String)}）。
     *
     * @param repo  仓库（已解析）
     * @param sha   commit sha
     * @param token 读凭据（可空）
     * @return commit 信息（不存在时 {@code exists=false}）
     */
    public GitLabApiClient.CommitInfo getCommit(Repo repo, String sha, String token) {
        if (isGitHub(repo)) {
            return gitHubApiClient.getCommit(projectRef(repo), sha, token);
        }
        return gitLabApiClient.getCommit(projectRef(repo), sha, token);
    }

    /**
     * 回查 commit 的 author/committer（对齐 07 §16.7.1 / §20.1，校验归属牵头人）。
     *
     * @param repoId 仓库
     * @param sha    commit sha
     * @return commit 身份信息（不存在时 {@code exists=false}）
     */
    public CommitAuthorInfo getCommitAuthor(Long repoId, String sha) {
        GitLabApiClient.CommitInfo c = getCommit(repoId, sha);
        return new CommitAuthorInfo(c.exists(), c.sha(), c.authorName(), c.authorEmail(),
                c.committerName(), c.committerEmail(), c.message());
    }

    // ---------- 能力：凭据 / 邮箱映射校验（对齐 §16.3.7 R3 / §16.3.6） ----------

    /** 校验凭据有效（调 GitLab {@code GET /user}；Mock 模式 token 非空即有效）。 */
    public boolean verifyUserCredential(String token) {
        return gitLabApiClient.whoAmI(token).valid();
    }

    /** 邮箱是否已注册为 GitLab 用户（{@code GET /users?search={email}}；Mock 模式返回模拟结果）。 */
    public boolean isEmailRegistered(String email, Long repoId) {
        Repo repo = repoId == null ? null : repoRepository.findById(repoId).orElse(null);
        if (repo != null) {
            requireGitLab(repo, "GitHub 用户邮箱映射校验");
        }
        String token = repo == null ? gitLabConfig.getToken() : resolveToken(repo);
        return gitLabApiClient.isEmailRegistered(email, token);
    }

    // ---------- 能力：状态回查（模式B 放行依据） ----------

    /**
     * 回查分支与 commit（模式B 唯一放行依据，对齐 07 §3.2 / §4.1 / §20.1）。
     *
     * <p>通过标准：① 分支存在；② 该分支 HEAD commit 真实存在；③ 与基线 diff 变更文件数 &gt; 0。
     * 追加 author/committer 身份校验（与牵头人一致性）写入结果，供审计。</p>
     *
     * <p><b>fail-closed（P1-1）</b>：{@code identityMatched} 仅在能<b>确证</b>一致时为 true；
     * 牵头人未解析（{@code leaderId=null}）/ 用户不存在 / 未配 gitEmail → 保持 {@code null}，
     * 并在 {@code identityMismatchReason} 给出明确原因，调用方须据此阻断（不得将 null 视为放行）。</p>
     *
     * <p><b>凭据必须用「当前操作人」的</b>（v1.3 修）：本方法原来没有 userId，读分支/commit 走
     * {@code resolveToken(repo)}（只认仓库绑定与全局 Token），于是<b>回查是匿名请求</b>——
     * 私有仓库返回 404 后被翻译成「分支不存在」。8081 实测：同一个分支，代码索引（传了 userId、
     * 用了个人 PAT）读得到，回查却说不存在。这两件事在界面上长得一模一样，用户会去改分支名，
     * 改到天亮也没用。</p>
     *
     * <p><b>三种失败必须分开说</b>：</p>
     * <ul>
     *   <li>上游 401/403 → {@code 凭据无权访问该仓库（HTTP 40x）}；</li>
     *   <li>404 且<b>没带任何凭据</b> → {@code 无法读取该仓库（未提供可用凭据…）}，
     *       <b>不下「分支不存在」的结论</b>——匿名读私有库必然是 404，把它当成事实就是误诊；</li>
     *   <li>404 且<b>带了凭据</b> → 这才是真的 {@code 分支不存在}。</li>
     * </ul>
     *
     * @param expectCommit 期望 commit（可空：为空则取分支 HEAD）
     * @param leaderId     登记牵头人（用于 author 一致性校验；为空则无法校验 → 结果 identityMatched=null）
     * @param actorUserId  当前操作人（用于取他的个人 Git 凭据；可空 = 只有仓库绑定/全局 Token，
     *                     这也是「无凭据」判定的依据之一）
     */
    public VerifyResult verifyBranchAndCommit(Long repoId, String branchName, String expectCommit,
                                              Long leaderId, Long actorUserId) {
        // 不带基线：老调用点/老任务。回查会退化到「按该提交的变更文件数判定」，并在 reason 里写明。
        return verifyBranchAndCommit(repoId, branchName, expectCommit, leaderId, actorUserId, null, null);
    }

    /**
     * 回查（带<b>基线</b>，V37 起的正路）。
     *
     * <p><b>为什么必须带基线</b>：判「有没有交付」要回答的是「这条分支相对它切出来的那个点有没有差异」，
     * 不是「这个 commit 改了几个文件」。后者在默认分支上恒为真——在 main 上回查也能通过，
     * 而那正是改前发生的事。</p>
     *
     * @param baseSha 任务创建时默认分支的 HEAD（空 = 未记录基线 → 退化到按 commit 变更数判定）
     * @param baseRef 默认分支名（仅用于文案）
     */
    public VerifyResult verifyBranchAndCommit(Long repoId, String branchName, String expectCommit,
                                              Long leaderId, Long actorUserId,
                                              String baseSha, String baseRef) {
        Repo repo = repoService.getOrThrow(repoId);
        RepoReadTokenResolver.ResolvedToken resolved = readTokenResolver.resolve(repo, actorUserId);
        String token = resolved.token();

        GitLabApiClient.BranchInfo branch;
        try {
            branch = getBranch(repo, branchName, token);
        } catch (UpstreamHttpException e) {
            if (!e.isAuthorizationFailure()) {
                // 5xx / 网络 / 其它 4xx：不是「读不到分支」能解释的，照旧上抛，不伪装成回查结论
                throw e;
            }
            String reason = "凭据无权访问该仓库（HTTP " + e.status() + "）：本次使用「"
                    + resolved.source().getLabel() + "」。请到「我的 Git 凭据」绑定对该仓库有"
                    + " read_repository 权限的 Token（与「代码索引」用的是同一套凭据）";
            log.warn("回查仓库 {} 分支 {}：凭据无权访问（HTTP {}）", repoId, branchName, e.status());
            return unreadable(null, reason, null);
        }
        boolean branchExists = branch.exists();
        String head = branch.commitSha();

        if (!branchExists && !resolved.present()) {
            // 匿名读私有库必然是 404：此时唯一能下的结论是「读不到」，不是「没有这个分支」。
            // 提前返回而不是走下面的 reason 分支，是为了连 diffSummary 都不写成「变更文件数：0」
            // ——那读起来像「查过了，确实没差异」。
            String reason = "无法读取该仓库：未提供可用凭据（当前来源：" + resolved.source().getLabel()
                    + "），或凭据无权访问。本次无法判断分支情况，请先绑定个人 Token 后重试";
            log.warn("回查仓库 {} 分支 {}：无可用凭据，读不到分支（不下「不存在」的结论）", repoId, branchName);
            return unreadable(null, reason, null);
        }

        boolean commitExists = false;
        // null = 读不出来（未知）。绝不能用 0 冒充：0 在下面代表「确实没有差异」这个事实结论。
        Integer changedCountRaw = null;
        String diffError = null;
        String authorName = null, authorEmail = null, committerName = null, committerEmail = null;
        boolean baseRecorded = baseSha != null && !baseSha.isBlank();
        String verifiedSha = null;
        // null = 未知（不是"没有变更"）；只有真的按基线比较过才会被赋值
        List<String> changedFiles = null;
        boolean changedFilesComplete = false;
        if (branchExists) {
            String sha = (expectCommit != null && !expectCommit.isBlank()) ? expectCommit : head;
            verifiedSha = sha;
            GitLabApiClient.CommitInfo commit = getCommit(repo, sha, token);
            commitExists = commit.exists();
            authorName = commit.authorName();
            authorEmail = commit.authorEmail();
            committerName = commit.committerName();
            committerEmail = commit.committerEmail();
            if (!baseRecorded) {
                // 退化路径（未记录基线）：按「这一个提交改了哪些文件」判定。
                // 口径不同，reason 里必须写明，不能让它读起来像「相对基线比较过」。
                changedCountRaw = commit.changedFileCount();
                diffError = commit.diffError();
            }
        }
        if (branchExists && commitExists && baseRecorded) {
            // 正路：基线 → 分支 head 的差异。head 用<b>被验的 commit</b>（expectCommit 优先），
            // 这样「分支已经往前走了、要验的是登记的那个 commit」时，比较的是登记点而不是最新点。
            GitLabApiClient.CompareInfo cmp = compare(repo, baseSha, verifiedSha, token);
            if (cmp.known()) {
                changedCountRaw = cmp.count();
                diffError = null;
                // 同一次 compare 的结果，顺手把清单带上去：不新增调用（AC9 的 times(1) 就靠这条）。
                // 归一化在这里做一次（PathNorm），对账侧不需要再猜"平台给的路径是什么形状"。
                changedFiles = new ArrayList<>();
                for (String f : cmp.changedFiles()) {
                    String norm = PathNorm.of(f);
                    if (norm != null && !norm.isBlank()) {
                        changedFiles.add(norm);
                    }
                }
                changedFilesComplete = !cmp.truncated();
            } else {
                // 读不出来：未知，不编 0（不通过由下面的 changedKnown 自然处理）
                changedCountRaw = null;
                diffError = cmp.error();
            }
        }
        boolean changedKnown = changedCountRaw != null;
        int changedCount = changedKnown ? changedCountRaw : 0;

        // 「变更文件数未知」不得当成 passed：拿一次请求失败去证明「有差异」或「没差异」都是编造
        boolean passed = branchExists && commitExists && changedKnown && changedCount > 0;

        // 【P1-1 fail-closed】author 一致性校验：仅当能<b>确证</b>一致时 identityMatched=true；
        // 牵头人未解析 / 用户不存在 / 未配 gitEmail → identityMatched 保持 null，但必须写入明确原因，
        // 供上层 fail-closed（不得将 null 视为放行）。
        Boolean identityMatched = null;
        String mismatchReason = null;
        if (passed) {
            if (leaderId == null) {
                mismatchReason = "无法完成 author 一致性校验：牵头人未解析（leaderId 为空）";
            } else {
                User leader = userRepository.findById(leaderId).orElse(null);
                if (leader == null) {
                    mismatchReason = "无法完成 author 一致性校验：牵头人不存在（" + leaderId + "）";
                } else if (leader.getGitEmail() == null || leader.getGitEmail().isBlank()) {
                    mismatchReason = "无法完成 author 一致性校验：牵头人未配置 git 邮箱";
                } else {
                    boolean matched = authorEmail != null
                            && authorEmail.trim().toLowerCase(Locale.ROOT)
                            .equals(leader.getGitEmail().trim().toLowerCase(Locale.ROOT));
                    identityMatched = matched;
                    if (!matched) {
                        mismatchReason = "实际：" + authorEmail + "，应为：" + leader.getGitEmail();
                    }
                }
            }
        }

        String reason;
        String err = (diffError == null || diffError.isBlank()) ? "未知原因" : diffError;
        String shortBase = shortSha(baseSha);
        String shortVerified = shortSha(verifiedSha);
        String baseLabel = (baseRef == null || baseRef.isBlank()) ? "默认分支" : baseRef;
        if (!branchExists) {
            // 走到这里一定是「带了凭据仍 404」，才是真的不存在（没凭据那档上面已提前返回）
            reason = "分支不存在：" + branchName;
        } else if (!commitExists) {
            reason = "分支 HEAD commit 不存在";
        } else if (!changedKnown) {
            // 与「没有差异」必须分开：前者是我们没取到，后者是查过了确实没有
            reason = baseRecorded
                    ? "无法读取与基线的差异（" + err + "），本次不能判定是否有差异"
                    : "无法读取变更文件（" + err + "），本次不能判定是否有差异";
        } else if (changedCount <= 0) {
            // 两种口径分别说，绝不混成一句「与基线无文件差异」
            reason = baseRecorded
                    ? "分支与基线 " + baseLabel + " 没有差异（分支就是基线本身，或没有新提交）"
                    : "本任务未记录基线，按提交 " + shortVerified + " 的变更文件数判定：该提交没有文件变更";
        } else {
            reason = baseRecorded
                    ? "相对基线 " + baseLabel + "@" + shortBase + " 变更 " + changedCount + " 个文件"
                    : "本任务未记录基线，按提交 " + shortVerified + " 的变更文件数判定：变更 "
                            + changedCount + " 个文件";
        }
        String diffSummary = "变更文件数：" + (changedKnown ? String.valueOf(changedCount) : "未知（未读取）")
                + (baseRecorded ? "（相对基线 " + baseLabel + "@" + shortBase + "）"
                        : "（未记录基线，按提交 " + shortVerified + "）");
        log.info("回查仓库 {} 分支 {}：passed={}（{}）", repoId, branchName, passed, reason);
        return new VerifyResult(branchExists, head, commitExists, diffSummary, passed,
                authorName, authorEmail, committerName, committerEmail, identityMatched, mismatchReason, reason,
                // 「未知」就传 null，不传 0：0 在 E2 里是「确实没变更」这个事实结论
                changedKnown ? changedCount : null,
                baseRef, baseSha, changedFiles, changedFilesComplete);
    }

    /** sha 的前 7 位（文案里用；空则返回「空」而不是 "null"）。 */
    private String shortSha(String sha) {
        if (sha == null || sha.isBlank()) {
            return "空";
        }
        return sha.length() <= 7 ? sha : sha.substring(0, 7);
    }

    /**
     * 「仓库读不到」时的回查结果：全 false，且 {@code reason} 说明是凭据问题而不是事实结论。
     *
     * <p>单列一个构造点，是为了让「读不到」这条路径与「查了但没有」在返回值上也长得不一样：
     * {@code diffSummary} 写「未读取」而不是「变更文件数：0」——后者会被读成「查过，确实没差异」。</p>
     */
    private VerifyResult unreadable(String head, String reason, String mismatchReason) {
        return new VerifyResult(false, head, false, "未读取（无法访问仓库）", false,
                null, null, null, null, null, mismatchReason, reason);
    }

    // ---------- 能力：webhook 监听（push → 仓库记忆增量更新） ----------

    /**
     * 处理 GitLab push 事件 → 触发仓库记忆增量更新（§5.3）。
     *
     * @param payload GitLab push payload（含 before/after/commits[].added|modified|removed）
     */
    @Transactional
    public RepoMemoryChangeLog handlePushEvent(Long repoId, Map<String, Object> payload) {
        String before = str(payload.get("before"));
        String after = str(payload.get("after"));
        List<RepoIndexService.ChangedFile> changed = extractChangedFiles(payload);
        RepoMemoryChangeLog log = repoIndexService.incrementalIndex(repoId, before, after, changed,
                ChangeSource.WEBHOOK);
        return log;
    }

    @SuppressWarnings("unchecked")
    private List<RepoIndexService.ChangedFile> extractChangedFiles(Map<String, Object> payload) {
        List<RepoIndexService.ChangedFile> result = new ArrayList<>();
        Object commits = payload.get("commits");
        if (commits instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> c) {
                    addAll(result, (List<Object>) c.get("added"), RepoIndexService.ADDED);
                    addAll(result, (List<Object>) c.get("modified"), RepoIndexService.MODIFIED);
                    addAll(result, (List<Object>) c.get("removed"), RepoIndexService.DELETED);
                }
            }
        }
        return result;
    }

    private void addAll(List<RepoIndexService.ChangedFile> target, List<Object> paths, String type) {
        if (paths == null) {
            return;
        }
        for (Object p : paths) {
            if (p != null) {
                target.add(new RepoIndexService.ChangedFile(String.valueOf(p), type));
            }
        }
    }

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    // ---------- 内部 ----------

    private String projectRef(Repo repo) {
        if (repo.getProjectId() != null && !repo.getProjectId().isBlank()) {
            return repo.getProjectId();
        }
        return repo.getRepoKey();
    }

    /** 该仓库是否走 GitHub（{@code provider} 为空/未知一律按 GITLAB 处理，保证存量行为不变）。 */
    private boolean isGitHub(Repo repo) {
        return repo != null && PROVIDER_GITHUB.equalsIgnoreCase(
                repo.getProvider() == null ? "" : repo.getProvider().trim());
    }

    /**
     * 断言该仓库由 GitLab 托管；GitHub 仓库调用未接入的能力时<b>直接拒绝</b>。
     *
     * <p>为什么抛异常而不是返回空结果：这些能力（approve 回查、MR 状态、身份回查）都是放行判定依据，
     * 返回「查不到」会被上层当成「没拦住」从而放行——那是安全漏洞，不是降级。
     * 只有明确失败才能让调用方走人工处理。</p>
     */
    private void requireGitLab(Repo repo, String capability) {
        if (isGitHub(repo)) {
            throw new BusinessException(400, "仓库「" + repo.getName() + "」托管在 GitHub，"
                    + capability + " 尚未支持 GitHub；请人工确认，不要按已通过处理");
        }
    }

    /**
     * 解析访问凭据（库中只存引用，明文由 K8s Secret / 环境变量注入）。
     *
     * <p>实现委托给 {@link RepoReadTokenResolver}（读/写共用的「仓库绑定 → 全局 Token」两层），
     * 不再在本类里重复一份 {@code env:} 前缀解析 + 按 provider 回退的逻辑——
     * 两处各写一套，改了一处另一处还在说旧话，这个仓已经栽过。
     * 这里传 {@code userId=null}：<b>写路径不取个人凭据</b>，push/MR 用的是牵头人本人凭据
     * （路径A，见 {@code CommitIdentity}），语义不同，不要合并。</p>
     *
     * @param repo 目标仓库
     * @return token（无可用时为空串，与历史行为一致）
     */
    private String resolveToken(Repo repo) {
        return readTokenResolver.resolve(repo, null).token();
    }

    /** 回查结果（模式B 放行依据 + author 校验留痕）。 */
    public record VerifyResult(
            boolean branchExists,
            String headCommit,
            boolean commitExists,
            String diffSummary,
            boolean passed,
            String authorName,
            String authorEmail,
            String committerName,
            String committerEmail,
            Boolean identityMatched,
            String identityMismatchReason,
            String reason,
            /**
             * 本次回查得到的<b>变更文件数</b>（V39，可空 = 读不出来）。
             *
             * <p><b>为什么要把它带出来</b>：证据等级 E2 要判「变更文件数 &gt; 0」，
             * 而它原来只存在于 {@code diffSummary} 的中文句子里。留在字符串里就只能靠解析，
             * 文案一改等级就静默漂移。带上它之后，判定侧有整数可用。</p>
             *
             * <p>口径随基线语义变化：有基线时是「相对基线的差异数」，无基线时是「该提交自身的变更数」，
             * 由 {@link #baseSha()} 是否为空区分（与 {@code diffSummary} 的口径一致）。</p>
             */
            Integer changedFileCount,
            /**
             * 本次回查用的基线分支名（V37，可空）。只用于留痕/文案：判定看 {@link #baseSha()}。
             */
            String baseRef,
            /**
             * 本次回查用的基线 sha（V37，可空 = 未记录基线 → 按被验提交的变更文件数判定）。
             *
             * <p><b>为什么要把「用了哪把尺子」带出来</b>：同一句「变更 3 个文件」在两种口径下含义不同
             * （相对基线 vs 单个提交）。调用方（任务行、审计、界面）要能说清是哪一种，
             * 否则读的人会以为「基准」是同一件事。</p>
             */
            String baseSha,
            /**
             * 本次回查读到的<b>变更文件路径</b>（P7 对账差额的原料，V43）。
             *
             * <p><b>{@code null} = 未知</b>（无基线 / compare 读失败 / 未走到比较那一步），
             * 与"空列表 = 一个都没变"是两件完全不同的事。差额计算拿它减包内路径集合；
             * 拿 {@code null} 当空列表，会得出"全部变更都在核对范围内"这句最强的保证——
             * 而那正是本仓反复栽的坑（{@code changedCount=null} vs {@code 0}、
             * 覆盖率"未采集" vs {@code 0.0%}、{@code NOT_VERIFIED} vs {@code FAIL}）。</p>
             *
             * <p>与 {@link #changedFileCount()} <b>同源</b>：都来自 {@code verifyBranchAndCommit} 里
             * 那一次 {@code compare}，不新增任何外部调用。</p>
             */
            List<String> changedFiles,
            /** {@link #changedFiles()} 是否完整（false = GitHub compare 的 300 条上限把它截断了）。 */
            boolean changedFilesComplete) {

        /** 兼容构造：不关心基线的一次性构造点（Mock 播种/测试）保持原样。 */
        public VerifyResult(boolean branchExists, String headCommit, boolean commitExists, String diffSummary,
                            boolean passed, String authorName, String authorEmail,
                            String committerName, String committerEmail, Boolean identityMatched,
                            String identityMismatchReason, String reason) {
            this(branchExists, headCommit, commitExists, diffSummary, passed, authorName, authorEmail,
                    committerName, committerEmail, identityMatched, identityMismatchReason, reason,
                    null, null, null, null, false);
        }

        /** 兼容构造：带变更数/基线、但没有变更清单（V39 时期的 15 参调用点）。 */
        public VerifyResult(boolean branchExists, String headCommit, boolean commitExists, String diffSummary,
                            boolean passed, String authorName, String authorEmail,
                            String committerName, String committerEmail, Boolean identityMatched,
                            String identityMismatchReason, String reason, Integer changedFileCount,
                            String baseRef, String baseSha) {
            this(branchExists, headCommit, commitExists, diffSummary, passed, authorName, authorEmail,
                    committerName, committerEmail, identityMatched, identityMismatchReason, reason,
                    changedFileCount, baseRef, baseSha, null, false);
        }

        public boolean hasIdentityCheck() {
            return identityMatched != null;
        }

        /** 本次是否真的按基线比较（false = 未记录基线，按单个提交判定）。 */
        public boolean comparedWithBase() {
            return baseSha != null && !baseSha.isBlank();
        }
    }

    /** commit 身份信息（回查 author/committer，用于模式B 校验/归属核对）。 */
    public record CommitAuthorInfo(
            boolean exists,
            String sha,
            String authorName,
            String authorEmail,
            String committerName,
            String committerEmail,
            String message) {
    }

    /**
     * MR approve 回查结果（认领感知，对齐 07 §18.4 / §18.7）。
     *
     * @param supported  是否成功读取 approval 状态（false = 无法感知）
     * @param approved   是否已 approve
     * @param stateRaw   GitLab 原始状态（approved / unapproved / unknown / no_mr）
     * @param approvedBy approve 人账号列表（归属核对用）
     */
    public record MrApprovalResult(
            boolean supported,
            boolean approved,
            String stateRaw,
            List<String> approvedBy,
            /**
             * 中文说明（可空）。「未 approve」有三种完全不同的原因（没人评审 / 最新是
             * CHANGES_REQUESTED / 读不到），{@code stateRaw} 是给库与机器看的码，
             * 这句是给人看的——两者分开，避免把中文塞进 {@code approve_state_raw} 列。
             */
            String note) {

        /**
         * 四参兼容构造（GitLab 与既有调用方）：不带中文说明。
         *
         * @param supported  是否读到了状态
         * @param approved   是否通过
         * @param stateRaw   原始状态码
         * @param approvedBy 已通过的人
         */
        public MrApprovalResult(boolean supported, boolean approved, String stateRaw, List<String> approvedBy) {
            this(supported, approved, stateRaw, approvedBy, null);
        }
    }
}
