package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.CodeGenFile;
import com.bank.aird.entity.Repo;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.repo.RepoService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 回查时的<b>内容对账</b>（路径C 形态1 的价值所在，P3）。
 *
 * <h3>它补的是哪个洞</h3>
 * <p>原来的回查只回答"这条分支相对基线<b>有没有</b>差异"。它证明不了"你推的就是平台给你的那份"——
 * 人可以把平台的产物改两个字、删一个文件再提交，回查照样绿。等级体系那边（E2）也是同一个形状：
 * 「有变更」≠「是这份变更」。</p>
 *
 * <h3>三类结论，不许合并</h3>
 * <ul>
 *   <li><b>matched</b>：分支上的内容与落库的产物逐字节一致；</li>
 *   <li><b>mismatched</b>：路径在、但内容不一样（改一个字节、换行符不同都算）；</li>
 *   <li><b>missing</b>：分支上根本没有这个文件。</li>
 * </ul>
 * <p>"改了"和"没推"对人意味着不同动作：前者要他把改动退回去或说明原因，后者要他补推。
 * 合并成一句"内容不一致"等于把两条路都堵死。</p>
 *
 * <h3>两条边界</h3>
 * <ol>
 *   <li><b>没落库就不判</b>：V42 之前的任务没有产物的内容，这时"对账"无从谈起。
 *       {@link ContentCheck#applied()} 为 false，调用方保持原判定——不能因为"没素材"就把任务判失败；</li>
 *   <li><b>读不到 ≠ 不一致</b>：读取失败（5xx / 无凭据）时抛错，让上层走"没取得结论"，
 *       绝不落成 {@code mismatched}。把"查不了"写成"你改坏了"，会让人去改一份本来没问题的代码。</li>
 * </ol>
 */
@Service
public class GeneratedContentVerifier {

    private static final Logger log = LoggerFactory.getLogger(GeneratedContentVerifier.class);

    /** 理由里最多列几个路径（verify_reason 是 varchar(1000)，列全了会被截断成半句）。 */
    static final int MAX_PATHS_IN_REASON = 5;

    private final GeneratedFileStore fileStore;
    private final GitLabSyncService gitLabSyncService;
    private final RepoService repoService;
    private final RepoReadAccess readAccess;

    public GeneratedContentVerifier(GeneratedFileStore fileStore, GitLabSyncService gitLabSyncService,
                                    RepoService repoService, RepoReadAccess readAccess) {
        this.fileStore = fileStore;
        this.gitLabSyncService = gitLabSyncService;
        this.repoService = repoService;
        this.readAccess = readAccess;
    }

    /**
     * 差额结论的四态。<b>不许压成两态。</b>
     *
     * <p>本仓已经在同一类坑里栽过四次：{@code changedCount=null} vs {@code 0}、
     * 覆盖率「未采集」vs {@code 0.0%}、{@code NOT_VERIFIED} vs {@code FAIL}、{@code applied=false} vs「一致」。
     * 每一次都是把"我不知道"写成了"我查过，没事"。</p>
     */
    public enum UnmatchedState {
        /** 列出来了，可信。 */
        KNOWN,
        /** 有变更但没读到清单（无基线 / compare 读失败）→ 不能写"0 个"。 */
        UNKNOWN,
        /** 上游截断（GitHub 300 条）→ 列出来的不全，必须说"不完整"。 */
        TRUNCATED,
        /** 该任务没有落库产物（applied=false）→ 差额无从谈起。 */
        NOT_APPLICABLE
    }

    /**
     * 对账差额：本次提交相对基线的变更集合 − 补丁包内路径集合。
     *
     * @param state 四态
     * @param paths 差额路径（{@code KNOWN}/{@code TRUNCATED} 时有意义）
     * @param note  为什么是这个状态（给人看的一句话，可空）
     */
    public record UnmatchedSet(UnmatchedState state, List<String> paths, String note) {

        /** 空清单的 KNOWN（"查过了，确实没有包外文件"）。 */
        public static UnmatchedSet known(List<String> paths) {
            return new UnmatchedSet(UnmatchedState.KNOWN, paths == null ? List.of() : paths, null);
        }

        /** 未知（附原因）。 */
        public static UnmatchedSet unknown(String note) {
            return new UnmatchedSet(UnmatchedState.UNKNOWN, List.of(), note);
        }
    }

    /**
     * 对账结论。
     *
     * @param applied      是否真的比过（false = 该任务没有落库产物，调用方保持原判定）
     * @param matched      一致的路径
     * @param mismatched   内容不一致的路径
     * @param missing      分支上缺失的路径
     * @param binarySkipped 平台不保存内容的二进制产物路径（<b>未比对</b>，不参与判定）
     * @param unmatched     对账差额（P7）：<b>永不参与判定</b>，只是"平台没看哪些文件"的事实
     */
    public record ContentCheck(boolean applied, List<String> matched, List<String> mismatched,
                               List<String> missing, List<String> binarySkipped,
                               UnmatchedSet unmatched) {

        /** 兼容 4 参调用（没有二进制项、差额未知）。 */
        public ContentCheck(boolean applied, List<String> matched, List<String> mismatched,
                            List<String> missing) {
            this(applied, matched, mismatched, missing, List.of(),
                    UnmatchedSet.unknown("未传入变更清单"));
        }

        /** 兼容 5 参调用（带二进制、差额未知）。 */
        public ContentCheck(boolean applied, List<String> matched, List<String> mismatched,
                            List<String> missing, List<String> binarySkipped) {
            this(applied, matched, mismatched, missing, binarySkipped, UnmatchedSet.unknown("未传入变更清单"));
        }

        /**
         * 内容对账是否判失败（只有真的比过、且真的比出差异才算）。
         *
         * <p><b>二进制不在其内</b>：平台本来就不保存它的内容（{@code content=null}），
         * 拿它去比 sha256 是拿 null 比一个真值——恒不相等，于是任务永久卡在
         * {@code BLOCKED_VERIFY_FAILED}，而导出侧又整包 409：人怎么做都过不了。
         * 那是"未比对"，不是"不一致"。</p>
         */
        public boolean failed() {
            // 差额（unmatched）**不在这里**：人多推一个工具脚本、顺手修一处格式、别人合并进来的内容，
            // 都不该让回查失败——判失败只会逼人把这些藏起来，而藏起来比多推几个文件危险得多。
            return applied && (!mismatched.isEmpty() || !missing.isEmpty());
        }

        /** 总数（一致 + 不一致 + 缺失；二进制未比对不计入，免得看起来像"已一致"）。 */
        public int total() {
            return matched.size() + mismatched.size() + missing.size();
        }
    }

    /**
     * 逐文件对账。
     *
     * @param taskId      任务
     * @param repoId      仓库
     * @param commit      被验 commit（分支上这个提交的树）
     * @param actorUserId 操作人（读私有仓库要用他本人的凭据）
     * @return 结论（永不为 null）
     */
    public ContentCheck verify(Long taskId, Long repoId, String commit, Long actorUserId) {
        return verify(taskId, repoId, commit, actorUserId, null, false, false);
    }

    /**
     * 逐文件对账（P7：带上回查那次 compare 已经取到的变更清单）。
     *
     * <p><b>为什么清单是入参而不是在这里再查一次</b>：两次 compare 之间上游可能变，
     * 会得出两份自相矛盾的结论；而且那是"同一事实问两遍"——本仓已经踩过。
     * 调用方把 {@code verifyBranchAndCommit} 里那一次的结果传进来即可（AC9 的 {@code times(1)}）。</p>
     *
     * @param changedFiles         本次提交相对基线的变更路径（{@code null} = 未知）
     * @param changedFilesComplete {@code changedFiles} 是否完整（GitHub 300 条截断时为 false）
     * @param baseRecorded         任务是否记录了基线（false → 差额只能判 UNKNOWN）
     */
    public ContentCheck verify(Long taskId, Long repoId, String commit, Long actorUserId,
                               List<String> changedFiles, boolean changedFilesComplete, boolean baseRecorded) {
        List<CodeGenFile> files = taskId == null ? List.of() : fileStore.listByTask(taskId);
        if (files.isEmpty() || repoId == null || commit == null || commit.isBlank()) {
            return new ContentCheck(false, List.of(), List.of(), List.of(), List.of(),
                    new UnmatchedSet(UnmatchedState.NOT_APPLICABLE, List.of(),
                            "该任务没有落库产物，不适用内容对账"));
        }
        // 【P6-2 入口门禁】先确认有凭据再读。没有凭据时发出去的是匿名请求，私有库一律 404，
        // 而 404 会被下面解释成"分支上没有这个文件"→ 界面写「缺失（没推上来）」，
        // 把"我没有读权限"说成"你没做"。这里直接 502「查不了」，一个文件都不判。
        Repo repo = repoService.getOrThrow(repoId);
        String readToken = readAccess.requireToken(repo, actorUserId, "回查内容对账");
        // 【P8-2 / QA R15】有凭据还不够：**被验 commit 本身能不能解析出来**才是那个更强的信号。
        // 解析不出来（仓库读不到 / token 失效 / 提交不存在）时，下面每个文件的 404 都会被写成
        // 「缺失（没推上来）」—— 把"平台查不了"说成"你没做"，是本项目反复在修的那类缺陷。
        // 所以这一步失败就整次「无法判定」，一个文件都不判。
        GitLabApiClient.CommitInfo probe = gitLabSyncService.getCommit(repo, commit, readToken);
        if (probe == null || !probe.exists()) {
            throw new BusinessException(502, "读不到被验提交的内容（回查内容对账）：提交 " + commit
                    + " 无法解析（仓库读不到，或该提交不存在），本次无法判定提交内容是否与平台生成的一致。"
                    + "这不代表提交有问题——请确认凭据对该仓库有效后重试。");
        }

        List<String> matched = new ArrayList<>();
        List<String> mismatched = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        List<String> binarySkipped = new ArrayList<>();
        for (CodeGenFile file : files) {
            String path = file.getFilePath();
            // 【P6-3】二进制产物：平台不保存其内容（content=null / change_hint=BINARY_UNSUPPORTED），
            // 拿它比 sha256 恒不相等 → 永久 BLOCKED_VERIFY_FAILED，而导出侧又整包 409，人怎么做都过不了。
            // 归类为"未比对"，不参与 failed 判定；如实计数并在通过理由里说出来。
            if (!file.hasContent() && !"delete".equalsIgnoreCase(file.getChangeHint())) {
                binarySkipped.add(path);
                continue;
            }
            String actual;
            try {
                actual = gitLabSyncService.getFileContent(repoId, commit, path, actorUserId);
            } catch (BusinessException e) {
                if (e.getCode() == 404) {
                    // 入口已经保证有凭据，所以这里的 404 只可能是"这个 ref 上确实没有这个文件"，
                    // 不再是"匿名请求读不到私有库"——两义在这里已经合一。
                    actual = null;
                } else {
                    // 读不到 ≠ 不一致：抛出去，让上层记「没取得结论」
                    throw new BusinessException(502, "内容对账失败（读取 " + path + " 时出错）：" + e.getMessage()
                            + "。本次无法判定提交内容是否与平台生成的一致。");
                }
            } catch (RuntimeException e) {
                throw new BusinessException(502, "内容对账失败（读取 " + path + " 时出错）：" + e.getMessage());
            }
            boolean isDelete = "delete".equalsIgnoreCase(file.getChangeHint());
            if (isDelete) {
                // 删除项：分支上应该已经没有它
                if (actual == null) {
                    matched.add(path);
                } else {
                    mismatched.add(path);
                }
                continue;
            }
            if (actual == null) {
                missing.add(path);
                continue;
            }
            String actualSha = GeneratedFileStore.sha256(actual);
            if (actualSha.equals(file.getSha256())) {
                matched.add(path);
            } else {
                mismatched.add(path);
            }
        }
        log.info("内容对账：taskId={} matched={} mismatched={} missing={} binarySkipped={}",
                taskId, matched.size(), mismatched.size(), missing.size(), binarySkipped.size());
        return new ContentCheck(true, matched, mismatched, missing, binarySkipped,
                unmatchedOf(files, changedFiles, changedFilesComplete, baseRecorded));
    }

    /**
     * 失败理由（形如「提交内容与平台生成的不一致：3 个文件被改动（a、b、c）、1 个缺失（d）」）。
     *
     * @param check 结论
     * @return 人话理由
     */
    public static String failureReason(ContentCheck check) {
        List<String> parts = new ArrayList<>();
        if (!check.mismatched().isEmpty()) {
            parts.add(check.mismatched().size() + " 个文件被改动（" + brief(check.mismatched()) + "）");
        }
        if (!check.missing().isEmpty()) {
            parts.add(check.missing().size() + " 个缺失（" + brief(check.missing()) + "）");
        }
        return "提交内容与平台生成的不一致：" + String.join("、", parts) + "，回查失败";
    }

    /**
     * 通过理由。
     *
     * @param check 结论
     * @return 人话理由
     */
    public static String passReason(ContentCheck check) {
        String base = check.total() + " 个文件与平台生成内容一致";
        // 差额：**只是在通过的结论后面补一句事实**，不改变放行（AC12）
        String unmatched = unmatchedReason(check.unmatched());
        if (unmatched != null) {
            base = base + "；" + unmatched;
        }
        if (check.binarySkipped().isEmpty()) {
            return base;
        }
        // 不能只说"一致"：二进制没比过，说成一致会让人以为平台核对过它的内容
        return base + "；另有 " + check.binarySkipped().size()
                + " 个二进制文件未比对（平台不保存其内容，也不为其判失败）";
    }

    /**
     * 差额 = 变更集合 − 包内路径集合。
     *
     * <p><b>删除项不算差额</b>：它在 manifest 里，分支上确实删掉了它，它<b>会</b>出现在变更清单里——
     * 那是包内文件，不是"平台没看的文件"。</p>
     *
     * @param files       落库产物（包内路径集合 P）
     * @param changedFiles 变更集合 C（null = 未知）
     * @param complete     C 是否完整
     * @param baseRecorded 是否记录了基线
     * @return 差额四态
     */
    static UnmatchedSet unmatchedOf(List<CodeGenFile> files, List<String> changedFiles,
                                    boolean complete, boolean baseRecorded) {
        if (!baseRecorded) {
            // 无基线时 C 是"这一个提交改了哪些文件"，与"分支相对基线改了什么"不是同一把尺子。
            // 拿它算差额，分支起点就存在的文件会全部被算成"额外"（或全不算）——两种都错。
            return UnmatchedSet.unknown("本任务未记录基线");
        }
        if (changedFiles == null) {
            return UnmatchedSet.unknown("未能取得本次提交的变更清单");
        }
        Set<String> packed = new HashSet<>();
        for (CodeGenFile f : files) {
            String p = PathNorm.of(f.getFilePath());
            if (p != null && !p.isBlank()) {
                packed.add(p);
            }
        }
        List<String> extra = new ArrayList<>();
        for (String raw : changedFiles) {
            String p = PathNorm.of(raw);
            if (p == null || p.isBlank() || packed.contains(p)) {
                continue;
            }
            extra.add(p);
        }
        Collections.sort(extra);
        return new UnmatchedSet(complete ? UnmatchedState.KNOWN : UnmatchedState.TRUNCATED, extra,
                complete ? null : "变更文件数超过上游返回上限，清单不完整");
    }

    /**
     * 差额的一句话（<b>前后端共用这一份真值</b>，界面不得另写一套说法）。
     *
     * <p>硬规则：{@code UNKNOWN} / {@code TRUNCATED} <b>不得</b>渲染成「0 个」或「全部在核对范围内」。</p>
     *
     * @param unmatched 差额
     * @return 人话；{@code NOT_APPLICABLE} 返回 {@code null}（不适用就不该多一句话）
     */
    public static String unmatchedReason(UnmatchedSet unmatched) {
        if (unmatched == null || unmatched.state() == UnmatchedState.NOT_APPLICABLE) {
            return null;
        }
        return switch (unmatched.state()) {
            case KNOWN -> unmatched.paths().isEmpty()
                    ? "本次提交的全部变更均在核对范围内"
                    : "另有 " + unmatched.paths().size() + " 个文件不在核对范围（" + brief(unmatched.paths())
                            + "）：平台未核对它们的内容";
            case TRUNCATED -> "变更文件超过上游返回上限，差额清单不完整；已列出 "
                    + unmatched.paths().size() + " 个（" + brief(unmatched.paths()) + "），可能还有遗漏";
            case UNKNOWN -> "未能取得本次提交的变更清单（" + nvlNote(unmatched.note())
                    + "），因此无法判断是否有核对范围之外的文件——这不是「没有」";
            case NOT_APPLICABLE -> null;
        };
    }

    private static String nvlNote(String note) {
        return note == null || note.isBlank() ? "原因未知" : note;
    }

    /** 路径列表 → 简称（超过 {@value #MAX_PATHS_IN_REASON} 个就省略，避免理由被列宽截断成半句）。 */
    private static String brief(List<String> paths) {
        if (paths.size() <= MAX_PATHS_IN_REASON) {
            return String.join(", ", paths);
        }
        return String.join(", ", paths.subList(0, MAX_PATHS_IN_REASON))
                + " 等 " + paths.size() + " 个";
    }
}
