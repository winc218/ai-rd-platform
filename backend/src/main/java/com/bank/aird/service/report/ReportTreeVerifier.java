package com.bank.aird.service.report;

import com.bank.aird.entity.Repo;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.service.identity.RepoReadTokenResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 报告 ↔ 代码树对账（E3 的唯一实现路径）。
 *
 * <h3>它回答的问题</h3>
 * <p>「你交给平台的这份报告字节，是不是就在那个提交的代码树里、一模一样？」</p>
 * <p>上传通道原本只有 {@code build-info.json} 里<b>自述</b>的 commit——那证明的是两个字符串相等，
 * 不是「这份文件存在于那个提交」。本类补的就是这一步：按约定路径把该 commit 的树取回来，
 * 只解出命中的几个 entry（{@link RepoArchiveReader}），算 sha256 与收到的字节比。</p>
 *
 * <h3>为什么必须按约定路径，而不是全树扫文件名</h3>
 * <p>全树扫 + 按文件名猜出来的绑定，<b>按口径本来就不算证据</b>：同名文件谁都能造一个放进仓库。
 * 约定路径 {@code <repo>/.aird/reports/{unit-test|api-test}/} 把「客户 CI 把报告提交进仓库」
 * 这件事变成一个可以被明确满足、也可以被明确违反的约定。没按约定提交 → 一律 E2，
 * 理由码是「报告未提交到约定路径」，<b>不复用</b>「树里没有这个文件」——后者会让客户以为
 * 平台在仓库里翻遍了没找到，而事实是平台只看了约定目录。</p>
 *
 * <h3>绝不改变接收结论</h3>
 * <p>对账失败<b>不影响</b> {@code receiptState}、{@code ownership}、{@code note}：
 * 这项能力只能提高「等级描述」，不能改变「这份报告收不收」。所以本类返回的结论只写进
 * V40 的四个新列，且任何异常都被收敛成 {@link TreeState#READ_FAILED} 的说明，
 * <b>永不向上抛</b>（一次归档读取抖动不该让一份合法报告传不进来）。</p>
 */
@Component
public class ReportTreeVerifier {

    private static final Logger log = LoggerFactory.getLogger(ReportTreeVerifier.class);

    /** 约定路径前缀的配置键（客户要换目录改配置，不要改代码）。 */
    public static final String PATH_PREFIX_KEY = "app.evidence.report-path-prefix";

    /** 默认约定路径前缀（相对仓库根）。 */
    public static final String DEFAULT_PATH_PREFIX = ".aird/reports";

    /** ⑥ 单元测试验证 的约定子目录。 */
    public static final String UNIT_TEST_DIR = "unit-test";

    /** ⑦ 接口用例与测试 的约定子目录。 */
    public static final String API_TEST_DIR = "api-test";

    /** 报告的说明列宽（与 V40 的 {@code report_tree_note varchar(512)} 对齐）。 */
    static final int NOTE_MAX = 512;

    /** 路径列的列宽（与 V40 的 {@code report_tree_paths varchar(512)} 对齐）。 */
    static final int PATHS_MAX = 512;

    /**
     * 对账状态。<b>这五态是机器可读的码</b>，会作为 {@code report_tree_note} 的前缀落库
     * （{@code <STATE>：<中文说明>}），判定器据此区分「为什么不是 E3」。
     *
     * <p>为什么不并成「通过/未通过」：没找到 / 内容不一致 / 没读到 / 没按约定路径提交，
     * 四者对用户的下一步动作完全不同——一次 5xx 让人重试，内容不一致让人查流水线，
     * 没按约定路径让人改 CI 的输出目录。压成一句「未通过」等于什么都没说。</p>
     */
    public enum TreeState {
        /** 约定路径下同名文件内容与上传件一致。 */
        VERIFIED,
        /** 仓库里有同名文件，但不在约定路径下。 */
        PATH_NOT_CONVENTIONAL,
        /** 约定路径下没有这份文件（树读到了，确实没有）。 */
        NOT_FOUND,
        /** 有同名文件但字节不一致。 */
        MISMATCH,
        /**
         * 上传方<b>声明了</b>报告所在提交，但那个提交读不到（404 / 归档失败 / 解包失败）。
         *
         * <p>与 {@link #READ_FAILED} 分开，是因为处置完全不同：代码提交读不到是<b>环境问题</b>（重试/查凭据）；
         * 声明的报告提交读不到，则很可能是<b>声明本身有问题</b>（编的、写错、还没 push）。
         * 更关键的是：这一态<b>绝不</b>回落到「按代码提交取树」——回落会把一个没被验证的声明
         * 洗成正常路径，而且不留痕迹。</p>
         */
        DECLARED_UNREADABLE,
        /** 树没读到（无仓库/无提交/取归档失败/归档解不开）——<b>未取得，不是不存在</b>。 */
        READ_FAILED
    }

    /**
     * 对账结论。
     *
     * @param state        状态
     * @param reportCommit 报告所在提交（<b>只有 {@link TreeState#VERIFIED} 时非空</b>）
     * @param paths        命中的文件路径（逗号分隔，可能为空）
     * @param note         {@code <STATE>：<中文说明>}，落 {@code report_tree_note}
     */
    public record Result(TreeState state, String reportCommit, String paths, String note) {

        /** 对账是否通过。 */
        public boolean verified() {
            return state == TreeState.VERIFIED;
        }

        /**
         * 落库用的三态布尔：通过 = true，其余 = false。
         *
         * <p>这里返回的是 {@link Boolean}，因为「没做过对账」在实体里是 {@code null}——
         * 调用方在「根本没调本类」时不要写这个字段。本类一旦被调用就一定做过尝试，
         * 所以失败的 {@code false} 是准确的事实（跑过、没通过），不是「不知道」。</p>
         *
         * @return true / false
         */
        public Boolean flag() {
            return verified();
        }

        /** 构造一个「未取得」的结论（给调用方兜底用，避免它自己拼文案）。 */
        public static Result readFailed(String reason) {
            return new Result(TreeState.READ_FAILED, null, null,
                    prefix(TreeState.READ_FAILED) + "未取得该提交的代码树（原因：" + nvl(reason) + "）");
        }

        /**
         * 构造「声明的报告提交读不到」的结论。
         *
         * <p>由<b>知道「这个锚点是上传方声明的」</b>的调用方转换得到：{@link ReportTreeVerifier} 自己
         * 只认「取树成功/失败」，不区分锚点从哪来。</p>
         *
         * @param declaredCommit 声明的报告提交
         * @param reason         取树失败原因
         * @return 结论
         */
        public static Result declaredUnreadable(String declaredCommit, String reason) {
            // 入参可能是上一步 READ_FAILED 的整句说明（带状态前缀）。这里把前缀摘掉再套自己的前缀，
            // 否则会落成「DECLARED_UNREADABLE：…（原因：READ_FAILED：未能读取…）」这种双前缀叠字。
            String detail = reason == null ? "未知原因" : reason;
            String readFailedPrefix = prefix(TreeState.READ_FAILED);
            if (detail.startsWith(readFailedPrefix)) {
                detail = detail.substring(readFailedPrefix.length());
            }
            return new Result(TreeState.DECLARED_UNREADABLE, null, null,
                    prefix(TreeState.DECLARED_UNREADABLE) + "声明的报告所在提交（"
                            + shortSha(declaredCommit) + "）不可读取或不存在（原因：" + detail + "）");
        }
    }

    private final RepoRepository repoRepository;
    private final RepoReadTokenResolver readTokenResolver;
    private final GitLabApiClient gitLabApiClient;
    private final GitHubApiClient gitHubApiClient;
    private final RepoArchiveReader archiveReader;

    /** 约定路径前缀；默认 {@code .aird/reports}（客户可通过配置改目录）。 */
    @Value("${" + PATH_PREFIX_KEY + ":" + DEFAULT_PATH_PREFIX + "}")
    private String pathPrefix = DEFAULT_PATH_PREFIX;

    public ReportTreeVerifier(RepoRepository repoRepository,
                              RepoReadTokenResolver readTokenResolver,
                              GitLabApiClient gitLabApiClient,
                              GitHubApiClient gitHubApiClient,
                              RepoArchiveReader archiveReader) {
        this.repoRepository = repoRepository;
        this.readTokenResolver = readTokenResolver;
        this.gitLabApiClient = gitLabApiClient;
        this.gitHubApiClient = gitHubApiClient;
        this.archiveReader = archiveReader;
    }

    /**
     * 对账一次。
     *
     * <p><b>本方法不抛异常</b>：所有失败都落成 {@link TreeState#READ_FAILED} 的说明。
     * 理由见类注释——一次归档读取抖动不该让一份合法报告传不进来。</p>
     *
     * @param repoId    取树用的仓库（可空：空则无法定位仓库 → 未取得）
     * @param stage     阶段（决定约定子目录 {@code unit-test} / {@code api-test}）
     * @param commit    <b>取树的锚点</b>：报告所在提交（上传方声明的 {@code reportCommitSha}；
     *                  未声明时是代码提交本身）。取到树并逐字节对上，就把这个 commit 记为
     *                  {@code report_commit}——它与代码提交可能不同（CI 把报告作为额外提交的情形），
     *                  那正是 E4「报告产生于代码之后」的前提
     * @param uploaded  上传件（<b>文件名 → 字节</b>；键必须是纯文件名）
     * @param actorId   操作人（用于解析他的个人读凭据，可空）
     * @return 对账结论（永不为 null）
     */
    public Result verify(Long repoId, MergedStageEnum stage, String commit,
                         Map<String, byte[]> uploaded, Long actorId) {
        if (commit == null || commit.isBlank()) {
            return Result.readFailed("本次没有可用于定位代码树的提交（平台未记录、上传时也未声明被验 commit）");
        }
        String stageDir = stageDir(stage);
        if (stageDir == null) {
            return Result.readFailed("阶段 " + (stage == null ? "（空）" : stage.name()) + " 没有报告通道");
        }
        if (repoId == null) {
            return Result.readFailed("该需求没有已登记提交的代码生成任务，无法确定报告所在仓库");
        }
        Repo repo = repoRepository.findById(repoId).orElse(null);
        if (repo == null) {
            return Result.readFailed("仓库不存在（repoId=" + repoId + "）");
        }
        String dir = RepoArchiveReader.normalizeDir(pathPrefix) + "/" + stageDir;

        byte[] archive;
        RepoReadTokenResolver.ResolvedToken resolved = readTokenResolver.resolve(repo, actorId);
        try {
            archive = fetchArchive(repo, commit, resolved.token());
        } catch (RuntimeException e) {
            log.warn("报告树对账：取归档失败（repoId={} commit={}）：{}", repoId, shortSha(commit), e.getMessage());
            return Result.readFailed(describeFetchFailure(e, resolved));
        }

        Set<String> wanted = new LinkedHashSet<>(uploaded == null ? Set.of() : uploaded.keySet());
        if (wanted.isEmpty()) {
            return Result.readFailed("本次没有可对账的文件");
        }

        RepoArchiveReader.Scan scan;
        try {
            scan = archiveReader.read(archive, dir, wanted::contains);
        } catch (RepoArchiveReader.ArchiveReadException e) {
            log.warn("报告树对账：归档读取失败（repoId={} commit={}）：{}", repoId, shortSha(commit), e.getMessage());
            return Result.readFailed(e.getMessage());
        }

        // 逐个文件名比对：少一个都不算通过（一份只有 jacoco 没有 build-info 的报告，
        // 无法证明「产出它的提交」是哪一个）。
        List<String> missing = new ArrayList<>();
        List<String> mismatched = new ArrayList<>();
        Set<String> matchedPaths = new LinkedHashSet<>();
        for (String name : wanted) {
            byte[] inTree = findByBaseName(scan.matched(), name);
            if (inTree == null) {
                missing.add(name);
                continue;
            }
            String expected = TestReportIngestService.sha256(uploaded.get(name));
            String actual = TestReportIngestService.sha256(inTree);
            if (expected == null || actual == null || !expected.equals(actual)) {
                mismatched.add(name + "（树 " + shortSha(actual) + " / 上传 " + shortSha(expected) + "）");
            } else {
                matchedPaths.add(pathOf(scan.matched(), name));
            }
        }

        if (!mismatched.isEmpty()) {
            return new Result(TreeState.MISMATCH, null, null,
                    prefix(TreeState.MISMATCH) + "约定路径 " + dir + " 下找到了同名文件，但内容与上传件不一致："
                            + String.join("；", mismatched));
        }
        if (!missing.isEmpty()) {
            if (scan.hasElsewhere()) {
                return new Result(TreeState.PATH_NOT_CONVENTIONAL, null, null,
                        prefix(TreeState.PATH_NOT_CONVENTIONAL) + "报告未提交到约定路径 " + dir
                                + "，仓库里同名文件出现在：" + String.join("、", scan.elsewhere())
                                + "（平台只认约定路径，不按文件名猜归属）");
            }
            String extra = scan.oversized().isEmpty() ? ""
                    : "；另有超单文件上限被跳过的文件：" + String.join("、", scan.oversized());
            return new Result(TreeState.NOT_FOUND, null, null,
                    prefix(TreeState.NOT_FOUND) + "约定路径 " + dir + " 下没有 " + String.join("、", missing)
                            + "（该提交的树已读到，共 " + scan.entriesSeen() + " 个条目）" + extra);
        }

        // 路径按字典序落库：同一份输入每次得到同一个字符串，导出件里才可比对
        List<String> sortedPaths = new ArrayList<>(matchedPaths);
        java.util.Collections.sort(sortedPaths);
        String paths = limit(String.join(",", sortedPaths), PATHS_MAX);
        String note = prefix(TreeState.VERIFIED) + "约定路径 " + dir + " 下 " + wanted.size()
                + " 份文件与上传件 sha256 一致";
        log.info("报告树对账通过：repoId={} commit={} paths={}", repoId, shortSha(commit), paths);
        return new Result(TreeState.VERIFIED, commit, paths, limit(note, NOTE_MAX));
    }

    // ---------- 内部 ----------

    /** 阶段 → 约定子目录；无报告通道的阶段返回 null。 */
    static String stageDir(MergedStageEnum stage) {
        if (stage == MergedStageEnum.UNIT_TEST_VERIFY) {
            return UNIT_TEST_DIR;
        }
        if (stage == MergedStageEnum.API_CASE_TEST) {
            return API_TEST_DIR;
        }
        return null;
    }

    /** 取归档；GitHub / GitLab 按 {@code repo.provider} 分派（不跨平台回退）。 */
    private byte[] fetchArchive(Repo repo, String commit, String token) {
        if (isGitHub(repo)) {
            return gitHubApiClient.getProjectArchive(projectRef(repo), commit, "zip", token);
        }
        return gitLabApiClient.getProjectArchive(projectRef(repo), commit, "zip", token);
    }

    /** 把取归档失败翻译成一句人话（含「没有可用读凭据」这个最常见的真因）。 */
    private String describeFetchFailure(RuntimeException e, RepoReadTokenResolver.ResolvedToken resolved) {
        String cause = e.getMessage() == null || e.getMessage().isBlank()
                ? e.getClass().getSimpleName() : e.getMessage();
        if (resolved == null || !resolved.present()) {
            return cause + "；当前无可用读凭据（" + (resolved == null ? "未知" : resolved.source().getLabel())
                    + "），匿名读取私有仓库只会得到 404";
        }
        return cause + "；本次使用的读凭据来源：" + resolved.source().getLabel();
    }

    /** 在「路径 → 字节」里按文件名找（同一个名字理论上只出现一次，取第一个）。 */
    private static byte[] findByBaseName(Map<String, byte[]> files, String baseName) {
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            if (RepoArchiveReader.baseName(e.getKey()).equals(baseName)) {
                return e.getValue();
            }
        }
        return null;
    }

    /** 同上，取路径。 */
    private static String pathOf(Map<String, byte[]> files, String baseName) {
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            if (RepoArchiveReader.baseName(e.getKey()).equals(baseName)) {
                return e.getKey();
            }
        }
        return baseName;
    }

    private static String projectRef(Repo repo) {
        if (repo.getProjectId() != null && !repo.getProjectId().isBlank()) {
            return repo.getProjectId();
        }
        return repo.getRepoKey();
    }

    private static boolean isGitHub(Repo repo) {
        return repo != null && "GITHUB".equalsIgnoreCase(
                repo.getProvider() == null ? "" : repo.getProvider().trim());
    }

    private static String prefix(TreeState state) {
        return state.name() + "：";
    }

    private static String nvl(String s) {
        return s == null || s.isBlank() ? "未知原因" : s;
    }

    private static String shortSha(String sha) {
        if (sha == null || sha.isBlank()) {
            return "空";
        }
        String s = sha.toLowerCase(Locale.ROOT);
        return s.length() <= 7 ? s : s.substring(0, 7);
    }

    private static String limit(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
