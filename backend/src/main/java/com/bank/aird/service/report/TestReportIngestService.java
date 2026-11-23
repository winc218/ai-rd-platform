package com.bank.aird.service.report;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.CoverageSample;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 测试报告接收（v3.1）：接收外部 jacoco/surefire 原始文件 → 校验归属 → 解析 → 落库留痕。
 *
 * <h3>平台不执行测试，只接收结果</h3>
 * <p>本类<b>不启动任何进程</b>、不跑 Maven、不生成覆盖率。它只做四件事：</p>
 * <ol>
 *   <li><b>校验</b>：文件类型白名单、体积上限、路径穿越、XML 外部实体（S1/S2/S4/S8）；</li>
 *   <li><b>归属</b>：{@code build-info.json} 的 commit 必须等于被验 commit（不看 XML 内时间戳）；</li>
 *   <li><b>解析</b>：jacoco 取行/分支覆盖率，surefire 取用例数/失败数/通过率；</li>
 *   <li><b>留痕</b>：每次接收一行 {@code test_report_ingest}，含文件 sha256 与归属结论。</li>
 * </ol>
 *
 * <h3>为什么每次接收都落一行（失败也落）</h3>
 * <p>「这份报告对不上提交」是需要事后可查的事实。只保留成功记录，会让「曾经传过一份
 * commit 不符的报告」在审计里彻底消失。</p>
 *
 * <h3>解析失败不判失败</h3>
 * <p>文件坏了 ≠ 测试没过。解析失败记 {@code NOT_VERIFIED} 并写明原因，
 * 让人去修文件，而不是让流水线以为「测试挂了」从而触发一轮无意义的重试。</p>
 */
@Service
public class TestReportIngestService {

    private static final Logger log = LoggerFactory.getLogger(TestReportIngestService.class);

    /** 单文件上限（S4）。jacoco.xml 超过 20MB 通常意味着把整棵源码树的行级明细都塞进来了。 */
    static final long MAX_FILE_BYTES = 20L * 1024 * 1024;

    /** 单次上传总上限（S4）。 */
    static final long MAX_TOTAL_BYTES = 50L * 1024 * 1024;

    /** 单次文件数上限（防「一口气传 10000 个 TEST-*.xml」把解析拖死）。 */
    static final int MAX_FILES = 200;

    public static final String ACTION_INGEST = "REPORT_INGEST";
    public static final String ACTION_REJECT = "REPORT_INGEST_REJECTED";

    /**
     * 「自证」报告的处理策略：{@link SelfDeclaredPolicy#ACCEPT}（默认）或
     * {@link SelfDeclaredPolicy#BLOCK}。
     *
     * <p>用<b>字段注入</b>而不是构造参数：本类构造器被单元测试直接 new（传 5 个 mock），
     * 加一个构造参数会逼所有调用点改签名，而这里只是一个策略开关。</p>
     *
     * <p>解析与默认值的理由都在 {@link SelfDeclaredPolicy}（包括「非法值回落 ACCEPT 但必须告警」）。</p>
     */
    @org.springframework.beans.factory.annotation.Value("${" + SelfDeclaredPolicy.KEY + ":" + SelfDeclaredPolicy.DEFAULT + "}")
    private String selfDeclaredPolicy = SelfDeclaredPolicy.ACCEPT;

    /**
     * 报告 ↔ 代码树对账（V40）。<b>字段注入 + required=false</b>：
     *
     * <p>本类构造器被单元测试直接 {@code new}（传 5 个 mock），加一个构造参数会逼所有调用点改签名。
     * 更重要的是语义：对账是<b>可选增强</b>——拿不到它（例如纯单测、或将来某个部署关掉这项能力）时，
     * 接收流程必须与改造前逐字一致，只是不写 V40 那几列。所以这里允许为 null，并在调用点显式判空。</p>
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ReportTreeVerifier reportTreeVerifier;

    /**
     * 祖先关系探测（V41，E4）。与 {@link #reportTreeVerifier} 同样的注入纪律：
     * 字段注入 + {@code required=false}，拿不到就跳过——探测是<b>可选增强</b>，
     * 缺席时接收流程必须与改造前逐字一致。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.bank.aird.service.evidence.AncestryProbe ancestryProbe;

    private final RequirementRepository requirementRepository;
    private final TestReportIngestRepository ingestRepository;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final AuditLogService auditLogService;
    private final IdGenerator idGenerator;

    public TestReportIngestService(RequirementRepository requirementRepository,
                                   TestReportIngestRepository ingestRepository,
                                   CodeGenTaskRepository codeGenTaskRepository,
                                   AuditLogService auditLogService,
                                   IdGenerator idGenerator) {
        this.requirementRepository = requirementRepository;
        this.ingestRepository = ingestRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.auditLogService = auditLogService;
        this.idGenerator = idGenerator;
    }

    /** 一个上传文件（已读成字节；名字只用于类型判定与留痕）。 */
    public record UploadedFile(String name, byte[] content) {
    }

    /** 一次接收的上下文。 */
    public record Command(MergedStageEnum stage, String commitSha, Long actorId, String actorName) {
    }

    /**
     * 接收一次报告。
     *
     * @param requirementId 需求 id
     * @param cmd           阶段 / 被验 commit（可空）/ 上传人
     * @param files         上传文件
     * @return 落库的接收流水行（含归属结论与解析出的数字）
     */
    @Transactional
    public TestReportIngest ingest(Long requirementId, Command cmd, List<UploadedFile> files) {
        requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));

        if (cmd.stage() == null
                || (cmd.stage() != MergedStageEnum.UNIT_TEST_VERIFY
                && cmd.stage() != MergedStageEnum.API_CASE_TEST)) {
            reject(requirementId, cmd, "只受理 ⑥ 单元测试验证（UNIT_TEST_VERIFY）与 ⑦ 接口用例与测试（API_CASE_TEST）的报告");
        }

        validateFiles(requirementId, cmd, files);

        // ---------- 分类 ----------
        byte[] jacoco = null;
        byte[] buildInfo = null;
        List<byte[]> junits = new ArrayList<>();
        List<String> junitNames = new ArrayList<>();
        // 文件名 → 字节：V40 的树对账要按名字逐个比 sha256，所以分类时就顺手攒一份
        Map<String, byte[]> uploaded = new LinkedHashMap<>();
        for (UploadedFile f : files) {
            String base = baseName(f.name());
            uploaded.putIfAbsent(base, f.content());
            if ("jacoco.xml".equals(base)) {
                jacoco = f.content();
            } else if ("build-info.json".equals(base)) {
                buildInfo = f.content();
            } else {
                junits.add(f.content());
                junitNames.add(base);
            }
        }
        if (jacoco == null && junits.isEmpty()) {
            reject(requirementId, cmd, "未收到可解析的报告：需要 jacoco.xml，或 TEST-*.xml / junit.xml 至少一份");
        }
        if (buildInfo == null) {
            // 没有归属凭据就不接收：一份无法确认「是哪个提交产出的」报告，
            // 收下来只会变成一张不能用于判定的数字。
            reject(requirementId, cmd, "缺少 build-info.json：报告归属校验必需（需含 commitSha 字段）");
        }

        // ---------- 归属 ----------
        String buildCommit = readCommit(buildInfo);
        if (buildCommit == null) {
            reject(requirementId, cmd, "build-info.json 缺少 commitSha 或为空，无法校验归属");
        }
        // 报告所在提交（可选声明）：CI 把报告作为**额外一个提交**提交进仓库时，报告不在代码提交的树里。
        // 没有这个声明，「报告所在提交」只能等于代码提交，E4（报告产生于代码之后）就永远不可能成立。
        // 它只是**声明**，不是证据：平台会去那个提交的树里逐字节比对，并要求那棵树里的 build-info
        // 指向代码提交——编不出来的。
        String declaredReportCommit = readReportCommit(buildInfo);
        // 平台记录的提交（含它属于哪个仓库）：归属比对与树对账都要用这一条
        CodeGenTask platformTask = latestTask(requirementId);
        String platformCommit = platformTask == null ? null : trimToNull(platformTask.getCommitSha());
        Long repoId = platformTask == null ? null : platformTask.getRepoId();
        String declared = trimToNull(cmd.commitSha());

        TestReportIngest.Ownership ownership;
        // VERIFIED 的凭据来源：note（给人看）与 basis（给下游机器读）必须一起定，
        // 否则就会出现「note 说了自证、门禁表却当成有外部锚点」这种半诚实状态。
        TestReportIngest.Basis basis = null;
        String ownershipNote;
        String target;
        if (platformCommit != null && declared != null && !sameCommit(platformCommit, declared)) {
            ownership = TestReportIngest.Ownership.MISMATCH;
            target = platformCommit;
            ownershipNote = "声明的被验 commit(" + shortSha(declared) + ") 与平台记录的提交("
                    + shortSha(platformCommit) + ") 不一致";
        } else {
            target = platformCommit != null ? platformCommit : declared;
            if (target == null) {
                ownership = TestReportIngest.Ownership.UNVERIFIABLE;
                ownershipNote = "平台无该需求的提交记录，且本次未声明被验 commit，无法校验归属";
            } else if (!sameCommit(buildCommit, target)) {
                ownership = TestReportIngest.Ownership.MISMATCH;
                ownershipNote = "归属不符：build-info 的 commit(" + shortSha(buildCommit)
                        + ") 与被验 commit(" + shortSha(target) + ") 不一致";
            } else {
                ownership = TestReportIngest.Ownership.VERIFIED;
                // 「平台无提交记录」时 target 就是上传人自己声明的值，比对两边同源。
                // 结论仍算 VERIFIED（降到 UNVERIFIABLE 会让无 codegen 记录的客户 CICD 场景全卡死，
                // 那是产品口径问题），但 note 不能说成「与平台记录一致」——那就成了拿上传人的话
                // 去证明上传人的话。这里把话说准：只证明报告自称对应哪个提交。
                if (platformCommit != null) {
                    basis = TestReportIngest.Basis.PLATFORM;
                    ownershipNote = "归属校验通过：build-info 的 commit(" + shortSha(buildCommit)
                            + ") 与被验 commit 一致";
                } else if (blockSelfDeclared()) {
                    // 来源是事实，采信是策略，两者分开记：basis 仍写 SELF_DECLARED（这份报告确实是自证），
                    // ownership 判为 UNVERIFIABLE（按本部署的策略，它不能用于放行）。
                    // 不抛异常、不拒收：行照常落库留痕——「传过一份只能自证的报告」这件事本身要可查。
                    basis = TestReportIngest.Basis.SELF_DECLARED;
                    ownership = TestReportIngest.Ownership.UNVERIFIABLE;
                    ownershipNote = "按配置 self-declared-policy=BLOCK，自证报告判为未验证：平台无该需求的提交记录，"
                            + "声明的 commit(" + shortSha(target) + ") 仅由上传人自述，无法与平台记录比对";
                } else {
                    basis = TestReportIngest.Basis.SELF_DECLARED;
                    ownershipNote = "自证通过：平台无该需求的提交记录，本次按上传人声明的 commit("
                            + shortSha(target) + ") 记账——该结论只证明「报告自称对应 "
                            + shortSha(target) + "」，不证明 " + shortSha(target) + " 就是待验代码";
                }
            }
        }

        // ---------- 解析 ----------
        TestReportIngest row = new TestReportIngest();
        row.setId(idGenerator.nextId());
        row.setRequirementId(requirementId);
        row.setStage(cmd.stage());
        row.setCommitSha(declared);
        row.setBuildInfoCommit(buildCommit);
        row.setOwnership(ownership);
        row.setOwnershipBasis(basis);
        row.setSource("UPLOAD");
        row.setIngestedBy(cmd.actorName());
        row.setIngestedAt(Instant.now());
        row.setBuildInfoSha256(sha256(buildInfo));
        row.setJacocoSha256(jacoco == null ? null : sha256(jacoco));
        row.setJunitSha256(junits.isEmpty() ? null : sha256(join(junits)));

        StringBuilder note = new StringBuilder(ownershipNote);
        try {
            if (jacoco != null) {
                JacocoParser.Totals t = JacocoParser.parse(jacoco);
                putIfCollected(row::setLineCoverage, t.lineSample());
                putIfCollected(row::setBranchCoverage, t.branchSample());
                note.append("；jacoco：行 ").append(text(t.lineSample())).append("、分支 ").append(text(t.branchSample()));
            }
            if (!junits.isEmpty()) {
                SurefireParser.Totals t = SurefireParser.parse(junits);
                row.setCaseCount(t.tests());
                row.setFailureCount(t.failures());
                row.setErrorCount(t.errors());
                row.setSkippedCount(t.skipped());
                putIfCollected(row::setPassRate, t.passRateSample());
                row.setFailedCases(limit(String.join("\n", t.failedCases()), 2000));
                note.append("；junit：").append(junitNames.size()).append(" 份、")
                        .append(t.tests()).append(" 用例、失败 ").append(t.failed())
                        .append("、通过率 ").append(text(t.passRateSample()));
            }
        } catch (ReportParseException e) {
            // 文件坏了 → 不判失败，也不落半截数字
            row.setReceiptState(TestReportIngest.ReceiptState.NOT_VERIFIED);
            row.setNote(limit(ownershipNote + "；解析失败：" + e.getMessage(), 500));
            ingestRepository.save(row);
            audit(row, cmd);
            log.warn("报告解析失败（requirementId={}, stage={}）：{}", requirementId, cmd.stage(), e.getMessage());
            return row;
        }

        // ---------- 接收结论 ----------
        TestReportIngest.ReceiptState state;
        if (ownership != TestReportIngest.Ownership.VERIFIED) {
            state = TestReportIngest.ReceiptState.NOT_VERIFIED;
        } else if (row.getFailureCount() != null
                && (row.getFailureCount() + nz(row.getErrorCount())) > 0) {
            state = TestReportIngest.ReceiptState.FAIL;
        } else {
            state = TestReportIngest.ReceiptState.PASS;
        }
        row.setReceiptState(state);
        row.setNote(limit(note.toString(), 500));

        // ---------- 代码树对账（V40）：只写新列，不动上面任何一处既有结论 ----------
        row.setRepoId(repoId);
        applyTreeBinding(row, cmd, ownership, target, declaredReportCommit, repoId, uploaded);
        // ---------- 先后关系（V41）：只有 E3 成立（拿到了 report_commit）才有得比 ----------
        applyAncestry(row, cmd, target, repoId);

        ingestRepository.save(row);
        audit(row, cmd);
        return row;
    }

    /**
     * 祖先关系探测（E4，V41）。
     *
     * <p><b>只在 E3 成立后做</b>：没有 {@code report_commit} 就没有「两个提交」，谈不上先后。
     * 此时两列留空（= 没探测），等级判定自然停在 E2 并给 {@code E3_REPORT_UPLOAD_ONLY}。
     * 写一个 UNKNOWN 反而会让界面显示「查过了，方向未知」——那不属实。</p>
     *
     * <p><b>探测失败不影响接收结论</b>（与树对账同一条纪律）：只写自己的两列。</p>
     *
     * @param row        待落库的报告行
     * @param cmd        接收上下文
     * @param codeCommit 被验代码提交
     * @param repoId     仓库
     */
    private void applyAncestry(TestReportIngest row, Command cmd, String codeCommit, Long repoId) {
        if (ancestryProbe == null || row.getReportCommit() == null) {
            return;
        }
        ancestryProbe.applyTo(row, repoId, codeCommit, row.getReportCommit(), cmd.actorId());
    }

    /**
     * 报告 ↔ 代码树对账（E3 的事实来源，设计 §3.5.1 / T03）。
     *
     * <p><b>三条纪律</b>：</p>
     * <ol>
     *   <li><b>不改接收结论</b>：{@code receiptState} / {@code ownership} / {@code note} 一个都不动。
     *       这项能力只能提高「等级描述」，不能改变「这份报告收不收」——否则一次归档抖动就会
     *       把一份合法报告判成没通过，而那是把网络问题写成了事实结论。</li>
     *   <li><b>归属不可信时不做</b>：{@code ownership != VERIFIED} 时连树都不取（省一次外部调用）。
     *       此时三列留空 = 「没做过对账」，与「查过不一致」是两件事。</li>
     *   <li><b>定位不到仓库时也不做</b>：{@code repoId == null} 说明平台连「这条需求的代码在哪个仓库」都不知道，
     *       那正是「只有上传通道」的处境。这里写成 {@code READ_FAILED} 会把「本来就没有这条链路」
     *       说成「这次没读到」，让人以为重试一次就有用。</li>
     *   <li><b>永不抛</b>：对账失败落成 {@code READ_FAILED} 说明，让人知道是「没读到」而不是「没有」。</li>
     * </ol>
     *
     * @param row       待落库的报告行
     * @param cmd       接收上下文
     * @param ownership 归属结论（决定要不要取树）
     * @param target    被验 commit（= 报告声称产出的那个代码提交）
     * @param declaredReportCommit 上传方声明的「报告所在提交」（可空；空则按代码提交取树）
     * @param repoId    取树用的仓库
     * @param uploaded  上传件（文件名 → 字节）
     */
    private void applyTreeBinding(TestReportIngest row, Command cmd, TestReportIngest.Ownership ownership,
                                  String target, String declaredReportCommit, Long repoId,
                                  Map<String, byte[]> uploaded) {
        if (reportTreeVerifier == null
                || ownership != TestReportIngest.Ownership.VERIFIED
                || repoId == null) {
            return;
        }
        // 取树的锚点：报告可能被 CI 作为额外提交放进仓库（情形二），此时报告不在代码提交的树里。
        // 没声明就按代码提交取 —— 与 V40 的口径完全一致（report_commit = code_commit → 同一提交）。
        String anchor = declaredReportCommit == null ? target : declaredReportCommit;
        ReportTreeVerifier.Result result;
        try {
            result = reportTreeVerifier.verify(repoId, cmd.stage(), anchor, uploaded, cmd.actorId());
        } catch (RuntimeException e) {
            // 兜底：报告树对账本身声明永不抛，走到这里说明有未预料的错误。
            // 仍然落一句「未取得」而不是留空——留空会被读成「这个功能没上线」。
            log.warn("报告树对账异常（requirementId={}, stage={}）：{}", row.getRequirementId(), cmd.stage(),
                    e.getMessage());
            result = ReportTreeVerifier.Result.readFailed(e.getMessage());
        }
        // 【纪律】**声明了报告提交却读不到，绝不回落到按代码提交取树**。
        // 回落等于把一个没被验证的声明洗成正常路径：客户编了个提交号，平台照旧给他算出一个等级，
        // 事后谁也看不出那句声明从来没成立过。这一态单独落库、单独给理由码。
        if (declaredReportCommit != null && result.state() == ReportTreeVerifier.TreeState.READ_FAILED) {
            result = ReportTreeVerifier.Result.declaredUnreadable(declaredReportCommit, result.note());
        }
        row.setReportTreeVerified(result.flag());
        row.setReportTreePaths(limit(result.paths(), 512));
        row.setReportTreeNote(limit(result.note(), 512));
        // 报告所在提交只在对账通过时才有值：没通过时「报告在哪个提交里」仍然未知，
        // 写一个值会让 E4 拿着一份没被证明的提交去比先后。
        row.setReportCommit(result.verified() ? result.reportCommit() : null);
    }

    /** 最近一次接收流水（新的在前），用于界面展示「收过几次、哪次没对上」。 */
    public List<TestReportIngest> history(Long requirementId) {
        return ingestRepository.findByRequirementIdOrderByIngestedAtDescIdDesc(requirementId);
    }

    /**
     * 启动时检查一次策略配置是否可识别。
     *
     * <p>放在这里而不是判定处，是为了**只告警一次**且出现在启动日志里：每传一份报告刷一条
     * warn 会被当成噪音忽略掉。最常见的错是环境变量名拼错（少个 D），此时静默回落等于
     * 让运维以为已收紧、实际仍在采信自证。</p>
     */
    @jakarta.annotation.PostConstruct
    void checkSelfDeclaredPolicy() {
        SelfDeclaredPolicy.warnIfUnrecognized(log, selfDeclaredPolicy);
    }

    /** 当前部署是否拒绝采信「自证」报告（解析规则见 {@link SelfDeclaredPolicy}）。 */
    private boolean blockSelfDeclared() {
        return SelfDeclaredPolicy.blocked(selfDeclaredPolicy);
    }

    // ---------- 校验 ----------

    private void validateFiles(Long requirementId, Command cmd, List<UploadedFile> files) {
        if (files == null || files.isEmpty()) {
            reject(requirementId, cmd, "未上传任何文件");
        }
        if (files.size() > MAX_FILES) {
            reject(requirementId, cmd, "文件数超过上限（" + MAX_FILES + "）");
        }
        long total = 0;
        for (UploadedFile f : files) {
            String raw = f.name() == null ? "" : f.name();
            // 路径穿越与符号链接（S8）：本服务不落盘，但名字来自客户端，
            // 一旦将来有人把「落盘」加回来，这里的前置校验仍然有效。
            if (raw.contains("..") || raw.startsWith("/") || raw.contains("\\")) {
                reject(requirementId, cmd, "文件名不合法（含路径分隔符或 ..）：" + raw);
            }
            String base = baseName(raw);
            if (!isAcceptedName(base)) {
                reject(requirementId, cmd, "不受理的文件类型：" + base
                        + "（只受理 jacoco.xml、junit.xml、TEST-*.xml、build-info.json）");
            }
            long len = f.content() == null ? 0 : f.content().length;
            if (len == 0) {
                reject(requirementId, cmd, "空文件：" + base);
            }
            if (len > MAX_FILE_BYTES) {
                reject(requirementId, cmd, "文件超过单包上限 20MB：" + base + "（" + len + " 字节）");
            }
            total += len;
        }
        if (total > MAX_TOTAL_BYTES) {
            reject(requirementId, cmd, "上传总量超过上限 50MB（" + total + " 字节）");
        }
    }

    private static boolean isAcceptedName(String base) {
        return "jacoco.xml".equals(base)
                || "junit.xml".equals(base)
                || "build-info.json".equals(base)
                || base.matches("TEST-.+\\.xml");
    }

    private void reject(Long requirementId, Command cmd, String reason) {
        // 拒绝也要留痕（S4「超限直接拒收并记审计」）。用独立事务：
        // 本方法紧接着抛异常，若用同一事务，这条审计会随回滚一起消失——
        // 那正是「查不到有人试图上传超限文件」的那种缺口。
        auditLogService.logRequiresNew(requirementId, cmd.actorId(), cmd.actorName(),
                ACTION_REJECT, null, null, Map.of("reason", reason));
        throw BusinessException.badRequest(reason);
    }

    private void audit(TestReportIngest row, Command cmd) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("stage", row.getStage() == null ? null : row.getStage().name());
        detail.put("ownership", row.getOwnership() == null ? null : row.getOwnership().name());
        detail.put("receiptState", row.getReceiptState() == null ? null : row.getReceiptState().name());
        detail.put("buildInfoCommit", row.getBuildInfoCommit());
        detail.put("declaredCommit", row.getCommitSha());
        detail.put("jacocoSha256", row.getJacocoSha256());
        detail.put("junitSha256", row.getJunitSha256());
        detail.put("buildInfoSha256", row.getBuildInfoSha256());
        // V40：树对账结论也进审计——「这份报告的 E3 是怎么来的」要能从事后记录里看出来
        detail.put("reportCommit", row.getReportCommit());
        detail.put("reportTreeVerified", row.getReportTreeVerified());
        detail.put("reportTreeNote", row.getReportTreeNote());
        // V41：先后关系也进审计——「E4 是怎么来的」要能从事后记录里看出来
        detail.put("ancestryState", row.getAncestryState() == null ? null : row.getAncestryState().name());
        detail.put("ancestryNote", row.getAncestryNote());
        detail.put("note", row.getNote());
        auditLogService.log(row.getRequirementId(), cmd.actorId(), cmd.actorName(),
                ACTION_INGEST, null, null, detail);
    }

    // ---------- 工具 ----------

    /**
     * 取 {@code build-info.json} 的 {@code reportCommitSha}（可选字段）。
     *
     * <p><b>为什么允许上传方声明这个提交</b>：26 号文 §6「情形二」是「CI 把报告作为额外一个 commit
     * 提交进仓库」。那种情况下报告<b>不在</b>代码提交的树里，若平台只认代码提交，E3 永远查不到、
     * E4（报告产生于代码之后）在定义上也就死了。</p>
     *
     * <p><b>为什么这不等于「让上传人自证」</b>：这个字段只是一句声明。平台拿到它之后会</p>
     * <ol>
     *   <li>去<b>那个提交</b>的树里找约定路径下的文件，逐字节比 sha256（编不出不存在的提交 404，
     *       也编不出树里没有的字节）；</li>
     *   <li>要求那棵树里的 {@code build-info.json} 自述的 commit 仍指向<b>代码提交</b>；</li>
     *   <li>先决条件没变：{@code ownership} 仍须 VERIFIED（与平台记录/上传声明一致）。</li>
     * </ol>
     * <p>三条都过，说明「这份字节确实存在于那个提交的树里」——声明只决定<b>去哪儿找</b>，不决定结论。</p>
     *
     * @param buildInfo {@code build-info.json} 字节
     * @return 声明的报告提交；缺字段/非法 JSON/为空时返回 null（按代码提交取树）
     */
    private static String readReportCommit(byte[] buildInfo) {
        return readJsonField(buildInfo, "reportCommitSha");
    }

    /** 取 {@code build-info.json} 的 commitSha；缺字段/非法 JSON 一律返回 null（由调用方拒收）。 */
    private static String readCommit(byte[] buildInfo) {
        return readJsonField(buildInfo, "commitSha");
    }

    /** 从 {@code build-info.json} 里取一个字符串字段（缺失/非法 JSON 返回 null）。 */
    private static String readJsonField(byte[] buildInfo, String field) {
        try {
            Map<?, ?> m = JsonUtil.fromJson(new String(buildInfo, java.nio.charset.StandardCharsets.UTF_8), Map.class);
            if (m == null) {
                return null;
            }
            Object v = m.get(field);
            return v == null ? null : trimToNull(String.valueOf(v));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 平台记录的该需求最近一次提交；没有则 null（→ 归属只能靠上传人声明）。
     *
     * <p>返回整条任务而不只是 sha：V40 的树对账还要知道「去哪个仓库取树」。</p>
     */
    private CodeGenTask latestTask(Long requirementId) {
        return codeGenTaskRepository
                .findFirstByRequirementIdAndCommitShaIsNotNullOrderByIdDesc(requirementId)
                .orElse(null);
    }

    /**
     * commit 比对：允许短 sha（≥7 位）按前缀比。
     *
     * <p>不接受「任一方为空」的相等——「不知道」不等于「一致」。</p>
     */
    static boolean sameCommit(String a, String b) {
        String x = trimToNull(a);
        String y = trimToNull(b);
        if (x == null || y == null) {
            return false;
        }
        x = x.toLowerCase(Locale.ROOT);
        y = y.toLowerCase(Locale.ROOT);
        int n = Math.min(Math.min(x.length(), y.length()), 40);
        if (n < 7) {
            return x.equals(y);
        }
        return x.regionMatches(0, y, 0, n);
    }

    private static String baseName(String name) {
        String n = name == null ? "" : name.replace('\\', '/');
        int i = n.lastIndexOf('/');
        return i >= 0 ? n.substring(i + 1) : n;
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String shortSha(String s) {
        String t = trimToNull(s);
        if (t == null) {
            return "（空）";
        }
        return t.length() <= 7 ? t : t.substring(0, 7);
    }

    private static void putIfCollected(java.util.function.Consumer<Double> setter, CoverageSample s) {
        if (s != null && s.collected()) {
            setter.accept(s.percent());
        }
    }

    private static String text(CoverageSample s) {
        if (s == null || !s.collected()) {
            return "未采集";
        }
        return String.format(Locale.ROOT, "%.2f%%", s.percent());
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    private static String limit(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static byte[] join(List<byte[]> parts) {
        int total = parts.stream().mapToInt(p -> p.length).sum();
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }

    static String sha256(byte[] bytes) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(bytes);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(String.format(Locale.ROOT, "%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            // JDK 必带 SHA-256；走到这里说明运行环境异常，返回 null 比编一个假哈希好
            return null;
        }
    }
}
