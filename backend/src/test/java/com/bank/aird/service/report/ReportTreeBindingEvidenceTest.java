package com.bank.aird.service.report;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.evidence.EvidenceAssessment;
import com.bank.aird.dto.evidence.EvidenceFacts;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.EvidenceLevel;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import com.bank.aird.service.evidence.EvidenceFactsCollector;
import com.bank.aird.service.evidence.EvidenceLevelResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T03 判据①~④：<b>接收报告时做的树对账，真的能把等级推到 E3</b>。
 *
 * <p><b>为什么要走完整链路（接收 → 落库 → 收集事实 → 判定）而不是单测判定器</b>：
 * 这一层最容易出的错不是算错，而是<b>没接线</b>——列建了、字段加了、没人写值，
 * 于是等级永远停在 E2 且没人发现（本仓有过先例）。所以这里断言的是
 * 「落库那一行具体是什么」+「拿它判出来是几级」。</p>
 *
 * <p><b>另有一条纪律单独钉住</b>：树对账失败<b>不许</b>改变接收结论
 * （{@code receiptState} / {@code note}）。这项能力只能提高等级描述，不能改变「这份报告收不收」。</p>
 */
@SpringBootTest
@Transactional
class ReportTreeBindingEvidenceTest {

    private static final String SHA = "abc1234def567890abc1234def567890abc12345";
    private static final String DIR = ".aird/reports/unit-test";
    private static final String AUTHOR_EMAIL = "tree-binding@abc-bank.com";

    @Autowired
    private TestReportIngestService ingestService;
    @Autowired
    private TestReportIngestRepository ingestRepository;
    @Autowired
    private EvidenceFactsCollector factsCollector;
    @Autowired
    private EvidenceLevelResolver resolver;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private CodeGenVerifyRecordRepository verifyRecordRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Repo repo;
    private Requirement requirement;
    private Map<String, byte[]> uploaded;

    @BeforeEach
    void setUp() {
        repo = new Repo();
        repo.setId(idGenerator.nextId());
        repo.setName("绑定仓库" + repo.getId());
        repo.setRepoKey("binding-" + repo.getId());
        repo.setGitlabUrl("http://gitlab.intra/x/binding.git");
        repo.setResponsibility("报告树绑定用例");
        repo = repoRepository.save(repo);

        requirement = new Requirement();
        requirement.setId(idGenerator.nextId());
        requirement.setCode("REQ-TREE-" + requirement.getId());
        requirement.setTitle("报告树绑定用例");
        requirement.setStatus(RequirementStatus.CODE_GEN_REVIEWING);
        requirement.setCreatedAt(Instant.now());
        requirement.setUpdatedAt(Instant.now());
        requirement = requirementRepository.save(requirement);

        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(requirement.getId());
        task.setMode(CodeGenMode.LOCAL);
        task.setStatus(CodeGenStatus.VERIFIED);
        task.setRepoId(repo.getId());
        task.setBranchName("feature/" + requirement.getCode());
        task.setCommitSha(SHA);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        codeGenTaskRepository.saveAndFlush(task);

        CodeGenVerifyRecord record = new CodeGenVerifyRecord();
        record.setId(idGenerator.nextId());
        record.setCodeGenTaskId(task.getId());
        record.setRepoId(repo.getId());
        record.setBranchName(task.getBranchName());
        record.setBranchExists(true);
        record.setCommitExists(true);
        record.setHeadCommit(SHA);
        record.setDiffSummary("变更文件数：3");
        record.setChangedFileCount(3);
        record.setPassed(true);
        record.setOperator("张开发");
        record.setVerifyTime(Instant.now());
        record.setAuthorName("张开发");
        record.setAuthorEmail(AUTHOR_EMAIL);
        record.setIdentityMatched(Boolean.TRUE);
        verifyRecordRepository.saveAndFlush(record);

        uploaded = new LinkedHashMap<>();
        uploaded.put("build-info.json", utf8("{\"commitSha\":\"" + SHA + "\"}"));
        uploaded.put("jacoco.xml", utf8("<report name=\"demo\"><counter type=\"LINE\" missed=\"1\" covered=\"9\"/></report>"));
        uploaded.put("TEST-Demo.xml", utf8("<testsuite name=\"DemoTest\" tests=\"3\" failures=\"0\"/>"));
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private List<TestReportIngestService.UploadedFile> files() {
        return uploaded.entrySet().stream()
                .map(e -> new TestReportIngestService.UploadedFile(e.getKey(), e.getValue()))
                .toList();
    }

    private TestReportIngest ingest() {
        TestReportIngest row = ingestService.ingest(requirement.getId(),
                new TestReportIngestService.Command(MergedStageEnum.UNIT_TEST_VERIFY, SHA, 7L, "张开发"),
                files());
        ingestRepository.flush();
        return row;
    }

    private EvidenceAssessment assess() {
        EvidenceFacts facts = factsCollector.collect(requirement.getId(), MergedStageEnum.UNIT_TEST_VERIFY);
        return resolver.assess(facts);
    }

    private void seedArchiveWithReportBytes() {
        Map<String, byte[]> tree = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> e : uploaded.entrySet()) {
            tree.put(DIR + "/" + e.getKey(), e.getValue());
        }
        gitLabApiClient.simulateMockArchive(repo.getRepoKey(), SHA, ArchiveFixtures.zip("proj-" + SHA, tree));
    }

    // ---------- 判据①：对账通过 → E3 ----------

    @Test
    @DisplayName("① 树对账通过 → 三列落库，且同一份事实判出 E3（不是 E2）")
    void verifiedTreeLiftsTheStageToE3() {
        seedArchiveWithReportBytes();

        TestReportIngest row = ingest();

        assertEquals(Boolean.TRUE, row.getReportTreeVerified(), "对账结论要落库：" + row.getReportTreeNote());
        assertEquals(SHA, row.getReportCommit(), "报告所在提交 = 取树用的 commit");
        assertNotNull(row.getReportTreePaths());
        assertTrue(row.getReportTreePaths().contains(DIR + "/jacoco.xml"), row.getReportTreePaths());
        assertEquals(repo.getId(), row.getRepoId(), "取树用的是哪个仓库要留痕，否则归属无法复核");

        EvidenceAssessment assessment = assess();
        assertEquals(EvidenceLevel.E3, assessment.level(),
                "树对账通过后必须到 E3；停在 E2 说明新列没接线：" + assessment.nextLevelBlockerText());
        assertEquals("E4_SAME_COMMIT", assessment.nextLevelBlockerCode(),
                "E4 要等祖先探测（T04）：同一提交谈不上先后");
    }

    // ---------- 判据②：内容不一致 → E2，且接收结论逐字不变 ----------

    @Test
    @DisplayName("② sha256 不符 → MISMATCH + E2；receiptState/note 与「没有这项功能时」逐字相同")
    void mismatchedTreeStaysAtE2AndDoesNotTouchReceipt() {
        seedArchiveWithReportBytes();
        TestReportIngest matched = ingest();

        // 同一份上传，换成一个「同名但内容不同」的树
        Map<String, byte[]> tree = new LinkedHashMap<>();
        tree.put(DIR + "/build-info.json", uploaded.get("build-info.json"));
        tree.put(DIR + "/jacoco.xml", utf8("<report name=\"demo\"><counter type=\"LINE\" missed=\"99\"/></report>"));
        tree.put(DIR + "/TEST-Demo.xml", uploaded.get("TEST-Demo.xml"));
        gitLabApiClient.simulateMockArchive(repo.getRepoKey(), SHA, ArchiveFixtures.zip("proj-" + SHA, tree));

        TestReportIngest mismatched = ingest();

        assertEquals(Boolean.FALSE, mismatched.getReportTreeVerified());
        assertTrue(mismatched.getReportTreeNote().startsWith("MISMATCH："), mismatched.getReportTreeNote());
        assertNull(mismatched.getReportCommit(), "没通过就没有「报告所在提交」");

        // 这项能力只能提高等级描述，不能改变「这份报告收不收」
        assertEquals(matched.getReceiptState(), mismatched.getReceiptState(),
                "树对账不许改变接收结论（同一份上传，两次必须同一结论）");
        assertEquals(matched.getNote(), mismatched.getNote(),
                "note 也不许动：对账结论写在自己的列里");
        assertEquals(TestReportIngest.Ownership.VERIFIED, mismatched.getOwnership());

        assertEquals(EvidenceLevel.E2, assess().level(), "树对不上就只能停在 E2");
        assertEquals("E3_TREE_MISMATCH", assess().nextLevelBlockerCode());
    }

    // ---------- 判据③：树里没有 → E2 + NOT_FOUND ----------

    @Test
    @DisplayName("③ 约定路径下没有这份文件 → NOT_FOUND + E2（理由要说「没有」，不是「没读到」）")
    void missingReportInTreeStaysAtE2() {
        Map<String, byte[]> tree = new LinkedHashMap<>();
        tree.put("src/main/java/A.java", utf8("class A {}"));
        gitLabApiClient.simulateMockArchive(repo.getRepoKey(), SHA, ArchiveFixtures.zip("proj-" + SHA, tree));

        TestReportIngest row = ingest();

        assertEquals(Boolean.FALSE, row.getReportTreeVerified());
        assertTrue(row.getReportTreeNote().startsWith("NOT_FOUND："), row.getReportTreeNote());
        assertEquals(EvidenceLevel.E2, assess().level());
        assertEquals("E3_TREE_NOT_FOUND", assess().nextLevelBlockerCode());
    }

    @Test
    @DisplayName("未按约定路径提交 → E2，理由码是「报告未提交到约定路径」（不复用「树里没有」）")
    void unconventionalPathHasItsOwnReasonCode() {
        Map<String, byte[]> tree = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> e : uploaded.entrySet()) {
            tree.put("target/surefire-reports/" + e.getKey(), e.getValue());
        }
        gitLabApiClient.simulateMockArchive(repo.getRepoKey(), SHA, ArchiveFixtures.zip("proj-" + SHA, tree));

        TestReportIngest row = ingest();

        assertTrue(row.getReportTreeNote().startsWith("PATH_NOT_CONVENTIONAL："), row.getReportTreeNote());
        EvidenceAssessment assessment = assess();
        assertEquals(EvidenceLevel.E2, assessment.level());
        assertEquals("E3_REPORT_PATH_NOT_CONVENTIONAL", assessment.nextLevelBlockerCode(),
                "不能复用「树里没有这个文件」——平台其实没在约定目录里看到它");
    }

    // ---------- 判据④：读失败 → READ_FAILED + E2，且不许说「不存在」 ----------

    @Test
    @DisplayName("④ 取归档 500 → READ_FAILED + E2；note 不含「不存在」，含「未取得」")
    void readFailureIsReportedAsNotObtained() {
        gitLabApiClient.simulateMockArchiveFailure(repo.getRepoKey(), SHA, "上游 500");

        TestReportIngest row = ingest();

        assertEquals(Boolean.FALSE, row.getReportTreeVerified());
        assertTrue(row.getReportTreeNote().startsWith("READ_FAILED："), row.getReportTreeNote());
        assertFalse(row.getReportTreeNote().contains("不存在"), row.getReportTreeNote());
        assertTrue(row.getReportTreeNote().contains("未取得"), row.getReportTreeNote());
        // 读失败也不许影响接收：报告本身是合法的
        assertEquals(TestReportIngest.ReceiptState.PASS, row.getReceiptState());
        assertEquals(EvidenceLevel.E2, assess().level());
        assertEquals("E3_TREE_READ_FAILED", assess().nextLevelBlockerCode());
    }

    @Test
    @DisplayName("历史行（没做过对账）→ E2 + 「上传通道未对账」，与「查过不一致」不是一回事")
    void historicalRowWithoutTreeCheckIsUploadOnly() {
        // 直接落一行「V40 之前」形态的报告：V40 的三列全空。
        // 用它才能测到「历史数据」这条路径——新收一份报告一定会跑对账，造不出 null。
        TestReportIngest historical = new TestReportIngest();
        historical.setId(idGenerator.nextId());
        historical.setRequirementId(requirement.getId());
        historical.setStage(MergedStageEnum.UNIT_TEST_VERIFY);
        historical.setCommitSha(SHA);
        historical.setBuildInfoCommit(SHA);
        historical.setOwnership(TestReportIngest.Ownership.VERIFIED);
        historical.setOwnershipBasis(TestReportIngest.Basis.PLATFORM);
        historical.setReceiptState(TestReportIngest.ReceiptState.PASS);
        historical.setCaseCount(3);
        historical.setFailureCount(0);
        historical.setSource("UPLOAD");
        historical.setIngestedBy("张开发");
        historical.setIngestedAt(Instant.now());
        ingestRepository.saveAndFlush(historical);

        assertNull(historical.getReportTreeVerified(), "没做过对账就是 null——不许默认成 false（那是「查过不一致」）");
        assertNull(historical.getReportTreeNote());
        assertNull(historical.getReportCommit());

        EvidenceAssessment assessment = assess();
        assertEquals(EvidenceLevel.E2, assessment.level());
        assertEquals("E3_REPORT_UPLOAD_ONLY", assessment.nextLevelBlockerCode(),
                "历史行只能停在「上传通道」这一档，不能说成「树里没有这个文件」");
    }
}
