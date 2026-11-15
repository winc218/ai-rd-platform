package com.bank.aird.service.report;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import com.bank.aird.service.AuditLogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 报告接收的判据：归属三态、拒收、解析失败、用例失败。
 *
 * <p>这些结论直接决定 ⑥⑦ 能不能放行，所以每一条都断言到「落库那一行具体是什么」，
 * 而不是「方法没抛异常」。</p>
 */
class TestReportIngestServiceTest {

    private static final long REQ = 100L;
    private static final String PLATFORM_COMMIT = "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678";

    private RequirementRepository requirementRepository;
    private TestReportIngestRepository ingestRepository;
    private CodeGenTaskRepository codeGenTaskRepository;
    private AuditLogService auditLogService;
    private TestReportIngestService service;

    @BeforeEach
    void setUp() {
        requirementRepository = mock(RequirementRepository.class);
        ingestRepository = mock(TestReportIngestRepository.class);
        codeGenTaskRepository = mock(CodeGenTaskRepository.class);
        auditLogService = mock(AuditLogService.class);

        Requirement r = new Requirement();
        r.setId(REQ);
        r.setCode("REQ-T1");
        r.setTitle("转账限额");
        when(requirementRepository.findById(REQ)).thenReturn(Optional.of(r));
        when(ingestRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(codeGenTaskRepository.findFirstByRequirementIdAndCommitShaIsNotNullOrderByIdDesc(REQ))
                .thenReturn(Optional.of(taskWithCommit(PLATFORM_COMMIT)));

        service = new TestReportIngestService(requirementRepository, ingestRepository,
                codeGenTaskRepository, auditLogService, new IdGenerator());
    }

    private static CodeGenTask taskWithCommit(String sha) {
        CodeGenTask t = new CodeGenTask();
        t.setId(1L);
        t.setCommitSha(sha);
        return t;
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static final String JACOCO = """
            <?xml version="1.0" encoding="UTF-8"?>
            <report name="demo">
              <counter type="BRANCH" missed="0" covered="10"/>
              <counter type="LINE" missed="5" covered="45"/>
            </report>
            """;

    private static final String JUNIT_OK = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="FooTest" tests="10" failures="0" errors="0" skipped="0"/>
            """;

    private static final String JUNIT_FAIL = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="FooTest" tests="10" failures="2" errors="0" skipped="0">
              <testcase name="t1" classname="FooTest"><failure message="boom"/></testcase>
              <testcase name="t2" classname="FooTest"><failure message="boom"/></testcase>
            </testsuite>
            """;

    private static TestReportIngestService.UploadedFile buildInfo(String sha) {
        return new TestReportIngestService.UploadedFile("build-info.json",
                bytes("{\"commitSha\":\"" + sha + "\"}"));
    }

    private TestReportIngestService.Command cmd(String commit) {
        return new TestReportIngestService.Command(MergedStageEnum.UNIT_TEST_VERIFY, commit, 7L, "张三");
    }

    // ---------- 归属 ----------

    @Test
    void 归属一致_接收成立并解析出数字() {
        TestReportIngest row = service.ingest(REQ, cmd(null), List.of(
                new TestReportIngestService.UploadedFile("jacoco.xml", bytes(JACOCO)),
                new TestReportIngestService.UploadedFile("TEST-FooTest.xml", bytes(JUNIT_OK)),
                buildInfo(PLATFORM_COMMIT)));

        assertEquals(TestReportIngest.Ownership.VERIFIED, row.getOwnership());
        assertEquals(TestReportIngest.ReceiptState.PASS, row.getReceiptState());
        assertEquals(90.0, row.getLineCoverage(), 0.001, "45/(45+5)=90%");
        assertEquals(100.0, row.getBranchCoverage(), 0.001);
        assertEquals(10, row.getCaseCount());
        assertEquals(100.0, row.getPassRate(), 0.001);
        assertNotNull(row.getJacocoSha256(), "必须留下文件指纹");
        assertNotNull(row.getJunitSha256());
        verify(ingestRepository).save(row);
        verify(auditLogService).log(eq(REQ), eq(7L), eq("张三"), eq(TestReportIngestService.ACTION_INGEST),
                isNull(), isNull(), any());
    }

    /**
     * 归属不符 → 既不算通过也不算失败。
     *
     * <p>这是本类最要紧的一条：报告确实是真的（能解析、覆盖率也够），但它不是这个提交产出的。
     * 拿它去放行，等于用「上一次提交的测试结果」给这一次签字。</p>
     */
    @Test
    void 归属不符_记未验证而不是失败() {
        TestReportIngest row = service.ingest(REQ, cmd(null), List.of(
                new TestReportIngestService.UploadedFile("jacoco.xml", bytes(JACOCO)),
                buildInfo("ffffffffffffffffffffffffffffffffffffffff")));

        assertEquals(TestReportIngest.Ownership.MISMATCH, row.getOwnership());
        assertEquals(TestReportIngest.ReceiptState.NOT_VERIFIED, row.getReceiptState());
        // 报告不成立时来源问题没有意义，不写 basis——免得下游把「对不上提交的报告」也按来源分类
        assertNull(row.getOwnershipBasis());
        // 数字仍然落库（报告本身是真的），但状态是「未验证」，门禁不会拿它放行
        assertEquals(90.0, row.getLineCoverage(), 0.001);
        assertTrue(row.getNote().contains("归属不符"), row.getNote());
        verify(ingestRepository).save(row);
    }

    /**
     * 归属通过与平台记录一致 → basis = PLATFORM。
     *
     * <p>这条与下面「自证」那条是<b>同一枚举值的两种来路</b>：都不写的话，⑧ 报告的门禁表
     * 只能显示「三项均达标」，看报告的人无法判断这些数字有没有外部锚点。</p>
     */
    @Test
    void 与平台记录比对通过_来源记PLATFORM() {
        TestReportIngest row = service.ingest(REQ, cmd(null), List.of(
                new TestReportIngestService.UploadedFile("jacoco.xml", bytes(JACOCO)),
                buildInfo(PLATFORM_COMMIT)));

        assertEquals(TestReportIngest.Ownership.VERIFIED, row.getOwnership());
        assertEquals(TestReportIngest.Basis.PLATFORM, row.getOwnershipBasis());
    }

    @Test
    void 平台无提交记录且未声明_记无法校验() {
        when(codeGenTaskRepository.findFirstByRequirementIdAndCommitShaIsNotNullOrderByIdDesc(REQ))
                .thenReturn(Optional.empty());

        TestReportIngest row = service.ingest(REQ, cmd(null), List.of(
                new TestReportIngestService.UploadedFile("jacoco.xml", bytes(JACOCO)),
                buildInfo(PLATFORM_COMMIT)));

        assertEquals(TestReportIngest.Ownership.UNVERIFIABLE, row.getOwnership());
        assertEquals(TestReportIngest.ReceiptState.NOT_VERIFIED, row.getReceiptState());
        assertTrue(row.getNote().contains("无法校验"), row.getNote());
    }

    /**
     * 平台无提交记录、但上传人自己声明了 commit → 判定仍是 VERIFIED，话术必须只说「自证」。
     *
     * <p>降级成 UNVERIFIABLE 会让「客户 CICD、平台无 codegen 记录」的场景全卡死，那是产品口径
     * 要拍板的事；但此时比对的两边同源（build-info 与 declared 都来自上传人），
     * 说「归属校验通过」就成了拿上传人的话去证明上传人的话。这条用例锁住的是**话术**：
     * 结论可以不变，界面上的说法不能替平台背书。</p>
     */
    @Test
    void 平台无提交记录但声明了commit_只说自证不说校验通过() {
        when(codeGenTaskRepository.findFirstByRequirementIdAndCommitShaIsNotNullOrderByIdDesc(REQ))
                .thenReturn(Optional.empty());

        TestReportIngest row = service.ingest(REQ, cmd(PLATFORM_COMMIT), List.of(
                new TestReportIngestService.UploadedFile("jacoco.xml", bytes(JACOCO)),
                buildInfo(PLATFORM_COMMIT)));

        assertEquals(TestReportIngest.Ownership.VERIFIED, row.getOwnership());
        assertTrue(row.getNote().contains("自证通过"), row.getNote());
        assertTrue(row.getNote().contains("不证明"), row.getNote());
        assertFalse(row.getNote().contains("归属校验通过"), row.getNote());
        // note 是给人看的，basis 是给下游机器读的：两者必须同时落下，
        // 否则会出现「note 说了自证、门禁表却当成有外部锚点」的半诚实状态。
        assertEquals(TestReportIngest.Basis.SELF_DECLARED, row.getOwnershipBasis());
    }

    @Test
    void 声明的提交与平台记录不一致_记不符() {
        TestReportIngest row = service.ingest(REQ, cmd("9999999"), List.of(
                new TestReportIngestService.UploadedFile("jacoco.xml", bytes(JACOCO)),
                buildInfo(PLATFORM_COMMIT)));

        assertEquals(TestReportIngest.Ownership.MISMATCH, row.getOwnership());
        assertTrue(row.getNote().contains("平台记录的提交"), row.getNote());
    }

    /** 短 sha（≥7 位）按前缀比对：CI 里 `git rev-parse --short` 很常见。 */
    @Test
    void 短sha按前缀比对() {
        TestReportIngest row = service.ingest(REQ, cmd(null), List.of(
                new TestReportIngestService.UploadedFile("jacoco.xml", bytes(JACOCO)),
                buildInfo(PLATFORM_COMMIT.substring(0, 7))));

        assertEquals(TestReportIngest.Ownership.VERIFIED, row.getOwnership());
    }

    // ---------- 拒收 ----------

    @Test
    void 缺buildInfo直接拒收并留痕() {
        BusinessException ex = assertThrows(BusinessException.class, () -> service.ingest(REQ, cmd(null),
                List.of(new TestReportIngestService.UploadedFile("jacoco.xml", bytes(JACOCO)))));

        assertTrue(ex.getMessage().contains("build-info.json"), ex.getMessage());
        verify(ingestRepository, never()).save(any());
        // 拒收要用独立事务留痕，否则随异常回滚就查不到了
        verify(auditLogService).logRequiresNew(eq(REQ), eq(7L), eq("张三"),
                eq(TestReportIngestService.ACTION_REJECT), isNull(), isNull(), any());
    }

    @Test
    void 不受理的文件类型被拒() {
        BusinessException ex = assertThrows(BusinessException.class, () -> service.ingest(REQ, cmd(null), List.of(
                new TestReportIngestService.UploadedFile("run.exe", bytes("MZ")),
                buildInfo(PLATFORM_COMMIT))));

        assertTrue(ex.getMessage().contains("不受理"), ex.getMessage());
    }

    @Test
    void 路径穿越文件名被拒() {
        BusinessException ex = assertThrows(BusinessException.class, () -> service.ingest(REQ, cmd(null), List.of(
                new TestReportIngestService.UploadedFile("../../etc/jacoco.xml", bytes(JACOCO)),
                buildInfo(PLATFORM_COMMIT))));

        assertTrue(ex.getMessage().contains("文件名不合法"), ex.getMessage());
    }

    @Test
    void 超过单文件上限被拒() {
        byte[] huge = new byte[(int) TestReportIngestService.MAX_FILE_BYTES + 1];
        BusinessException ex = assertThrows(BusinessException.class, () -> service.ingest(REQ, cmd(null), List.of(
                new TestReportIngestService.UploadedFile("jacoco.xml", huge),
                buildInfo(PLATFORM_COMMIT))));

        assertTrue(ex.getMessage().contains("20MB"), ex.getMessage());
    }

    @Test
    void 只允许六和七阶段() {
        BusinessException ex = assertThrows(BusinessException.class, () -> service.ingest(REQ,
                new TestReportIngestService.Command(MergedStageEnum.CODE_GEN_REVIEW, null, 7L, "张三"),
                List.of(new TestReportIngestService.UploadedFile("jacoco.xml", bytes(JACOCO)),
                        buildInfo(PLATFORM_COMMIT))));

        assertTrue(ex.getMessage().contains("只受理"), ex.getMessage());
    }

    // ---------- 解析失败与用例失败 ----------

    /** 文件坏了不判失败：把「文件坏了」说成「测试挂了」会触发一轮无意义的重试。 */
    @Test
    void 解析失败记未验证且不抛异常() {
        TestReportIngest row = service.ingest(REQ, cmd(null), List.of(
                new TestReportIngestService.UploadedFile("jacoco.xml", bytes("<html>not a report</html>")),
                buildInfo(PLATFORM_COMMIT)));

        assertEquals(TestReportIngest.ReceiptState.NOT_VERIFIED, row.getReceiptState());
        assertNull(row.getLineCoverage(), "解析失败不得留下半截数字");
        assertTrue(row.getNote().contains("解析失败"), row.getNote());
        verify(ingestRepository).save(row);
    }

    @Test
    void 有用例失败_接收结论为失败() {
        TestReportIngest row = service.ingest(REQ, cmd(null), List.of(
                new TestReportIngestService.UploadedFile("TEST-FooTest.xml", bytes(JUNIT_FAIL)),
                buildInfo(PLATFORM_COMMIT)));

        assertEquals(TestReportIngest.ReceiptState.FAIL, row.getReceiptState());
        assertEquals(2, row.getFailureCount());
        assertEquals(80.0, row.getPassRate(), 0.001, "8/10 通过");
        assertTrue(row.getFailedCases().contains("FooTest#t1"), row.getFailedCases());
    }

    /** 审计里要能查到「传的是哪份文件」——sha256 是唯一能事后对齐的方式。 */
    @Test
    void 审计记录包含文件指纹与归属结论() {
        service.ingest(REQ, cmd(null), List.of(
                new TestReportIngestService.UploadedFile("jacoco.xml", bytes(JACOCO)),
                buildInfo(PLATFORM_COMMIT)));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Object> detail = ArgumentCaptor.forClass(Object.class);
        verify(auditLogService).log(eq(REQ), eq(7L), eq("张三"), eq(TestReportIngestService.ACTION_INGEST),
                isNull(), isNull(), detail.capture());
        String json = String.valueOf(detail.getValue());
        assertTrue(json.contains("VERIFIED"), json);
        assertTrue(json.contains("jacocoSha256"), json);
    }
}
