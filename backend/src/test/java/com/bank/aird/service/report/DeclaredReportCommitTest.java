package com.bank.aird.service.report;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.evidence.EvidenceAssessment;
import com.bank.aird.dto.evidence.EvidenceFacts;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.AncestryState;
import com.bank.aird.enums.ChangedCountSource;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.EvidenceLevel;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import com.bank.aird.service.evidence.EvidenceFactsCollector;
import com.bank.aird.service.evidence.EvidenceLevelResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code reportCommitSha}（声明的报告所在提交，T04 批准的窄通道）上的两条纪律。
 *
 * <p><b>纪律一：声明了却读不到，不许回落到「按代码提交取树」。</b>
 * 回落会把「我编了一个提交号」洗成正常路径——平台照旧算出一个等级，事后谁也看不出
 * 那句声明从来没成立过。本类用一组对照证明这条真的在执行：<b>同一份代码树里本来就有报告</b>
 * （回落必然成功），但我们仍然判 E2 并给出专用理由码。</p>
 *
 * <p><b>纪律二：树里的 build-info 必须指回被验的代码提交。</b>
 * 这是 E3 里唯一一条「报告属于这段代码」的绑定。比对用前缀容错——
 * 短 sha 与全 sha 是同一个提交，把格式差异当成事实差异会让一条完全正确的报告被判死。</p>
 */
@SpringBootTest
@Transactional
class DeclaredReportCommitTest {

    private static final String CODE = "c0de1111aaaa2222bbbb3333cccc4444dddd5555";
    private static final String REPORT = "rep07777eeee8888ffff9999aaaa0000bbbb1111";
    private static final String DIR = ".aird/reports/unit-test";
    private static final String AUTHOR_EMAIL = "declared@abc-bank.com";

    @Autowired
    private TestReportIngestService ingestService;
    @Autowired
    private TestReportIngestRepository ingestRepository;
    @Autowired
    private EvidenceFactsCollector factsCollector;
    @Autowired
    private EvidenceLevelResolver resolver;
    @Autowired
    private GitHubApiClient gitHubApiClient;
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

    // ---------- 夹具 ----------

    private record Fixture(Repo repo, Requirement requirement) {
    }

    private Fixture fixture(String tag) {
        Repo repo = new Repo();
        repo.setId(idGenerator.nextId());
        repo.setProvider("GITHUB");
        repo.setName("声明提交仓库" + repo.getId());
        repo.setRepoKey("owner/declared-" + tag + "-" + repo.getId());
        repo.setGitlabUrl("http://git.intra/x/declared.git");
        repo.setResponsibility("声明报告提交用例");
        repo = repoRepository.save(repo);

        Requirement req = new Requirement();
        req.setId(idGenerator.nextId());
        req.setCode("REQ-DECL-" + tag + "-" + req.getId());
        req.setTitle("声明报告提交用例 " + tag);
        req.setStatus(RequirementStatus.CODE_GEN_REVIEWING);
        req.setCreatedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        req = requirementRepository.save(req);

        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(req.getId());
        task.setMode(CodeGenMode.LOCAL);
        task.setStatus(CodeGenStatus.VERIFIED);
        task.setRepoId(repo.getId());
        task.setBranchName("feature/" + req.getCode());
        task.setCommitSha(CODE);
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
        record.setHeadCommit(CODE);
        record.setDiffSummary("变更文件数：3");
        record.setChangedFileCount(3);
        record.setPassed(true);
        record.setOperator("张开发");
        record.setVerifyTime(Instant.now());
        record.setAuthorName("张开发");
        record.setAuthorEmail(AUTHOR_EMAIL);
        record.setIdentityMatched(Boolean.TRUE);
        verifyRecordRepository.saveAndFlush(record);

        return new Fixture(repo, req);
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** 上传件：build-info（可带 reportCommitSha）+ jacoco + TEST-*.xml。 */
    private Map<String, byte[]> uploaded(String reportCommitDeclared) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("build-info.json", utf8(reportCommitDeclared == null
                ? "{\"commitSha\":\"" + CODE + "\"}"
                : "{\"commitSha\":\"" + CODE + "\",\"reportCommitSha\":\"" + reportCommitDeclared + "\"}"));
        files.put("jacoco.xml", utf8("<report name=\"demo\"><counter type=\"LINE\" missed=\"1\" covered=\"9\"/></report>"));
        files.put("TEST-Demo.xml", utf8("<testsuite name=\"DemoTest\" tests=\"3\" failures=\"0\"/>"));
        return files;
    }

    /** 把上传件原样放进某个提交的约定目录。 */
    private void seedTree(Fixture f, String commit, Map<String, byte[]> files) {
        Map<String, byte[]> tree = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            tree.put(DIR + "/" + e.getKey(), e.getValue());
        }
        gitHubApiClient.simulateMockArchive(f.repo().getRepoKey(), commit, zip("proj-" + commit, tree));
    }

    private static byte[] zip(String topDir, Map<String, byte[]> files) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : files.entrySet()) {
                zos.putNextEntry(new ZipEntry(topDir + "/" + e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    private TestReportIngest ingest(Fixture f, Map<String, byte[]> files) {
        List<TestReportIngestService.UploadedFile> list = new ArrayList<>();
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            list.add(new TestReportIngestService.UploadedFile(e.getKey(), e.getValue()));
        }
        TestReportIngest row = ingestService.ingest(f.requirement().getId(),
                new TestReportIngestService.Command(MergedStageEnum.UNIT_TEST_VERIFY, CODE, 7L, "张开发"),
                list);
        ingestRepository.flush();
        return row;
    }

    private EvidenceAssessment assess(Fixture f) {
        return resolver.assess(factsCollector.collect(f.requirement().getId(), MergedStageEnum.UNIT_TEST_VERIFY));
    }

    // ---------- 纪律一 ----------

    @Test
    @DisplayName("声明了报告提交却读不到 → E2 + 专用理由码，且**不回落到按代码提交取树**")
    void declaredCommitThatCannotBeReadDoesNotFallBack() {
        Fixture f = fixture("unreadable");
        Map<String, byte[]> declared = uploaded(REPORT);
        // 代码提交的树里本来就有这份报告：一旦实现里写了「读不到就按代码提交再试一次」，
        // 这条用例就会绿——它就是为了让那次回落当场现形。
        seedTree(f, CODE, declared);
        gitHubApiClient.simulateMockArchiveFailure(f.repo().getRepoKey(), REPORT, "归档 404");

        TestReportIngest failed = ingest(f, declared);

        assertEquals(Boolean.FALSE, failed.getReportTreeVerified());
        assertTrue(failed.getReportTreeNote().startsWith("DECLARED_UNREADABLE："), failed.getReportTreeNote());
        assertFalse(failed.getReportTreeNote().contains("READ_FAILED："),
                "双前缀说明前一步的原因被人手动拼进来了：" + failed.getReportTreeNote());
        assertNull(failed.getReportCommit(), "没读到就没有「报告所在提交」");
        assertNull(failed.getAncestryState(), "E3 没成立就不该探测先后");

        EvidenceAssessment assessment = assess(f);
        assertEquals(EvidenceLevel.E2, assessment.level());
        assertEquals("E3_DECLARED_REPORT_COMMIT_UNREADABLE", assessment.nextLevelBlockerCode(),
                "专用理由码：声明本身有问题，不是环境抖动");

        // 对照：同一份树、不声明 → 走代码提交 → E3。证明「回落本来是能成功的」，我们没有回。
        Map<String, byte[]> noDeclaration = uploaded(null);
        seedTree(f, CODE, noDeclaration);
        ingest(f, noDeclaration);
        assertEquals(EvidenceLevel.E3, assess(f).level(),
                "对照组的 E3 说明：刚才那份 E2 不是因为树不存在，而是因为我们没回落");
    }

    // ---------- 纪律二（判定器层：这一态在入库链路上会被归属校验提前拦住） ----------

    @Test
    @DisplayName("树里的 build-info 指向别的提交 → E2 + 专用理由码（不再笼统写「内容不一致」）")
    void buildInfoPointingElsewhereHasItsOwnBlocker() {
        EvidenceAssessment a = resolver.assess(facts("deadbeefdeadbeefdeadbeefdeadbeefdeadbeef", CODE));

        assertEquals(EvidenceLevel.E2, a.level());
        assertEquals("E3_BUILD_INFO_COMMIT_MISMATCH", a.nextLevelBlockerCode());
    }

    @Test
    @DisplayName("短 sha 与全 sha 指同一个提交 → 不算「指向别的提交」（前缀容错）")
    void shortShaOfTheSameCommitIsNotAMismatch() {
        EvidenceAssessment a = resolver.assess(facts(CODE.substring(0, 7), CODE));

        assertEquals(EvidenceLevel.E3, a.level(), "格式差异不是事实差异：" + a.nextLevelBlockerText());
        assertEquals("E4_SAME_COMMIT", a.nextLevelBlockerCode());
    }

    /**
     * 一条「⑤ 已回查通过、⑥ 报告树对账也通过」的事实，只把 build-info 的 commit 换掉。
     *
     * @param buildInfoCommit build-info.json 自述的 commit
     * @param codeCommit      平台记录的代码提交
     * @return 事实篮子
     */
    private EvidenceFacts facts(String buildInfoCommit, String codeCommit) {
        return new EvidenceFacts(
                MergedStageEnum.UNIT_TEST_VERIFY, 1L, 2L, "GITHUB", "feature/x", codeCommit,
                "main", "base1111", 9L, Instant.parse("2026-11-20T10:00:00Z"), Boolean.TRUE, Boolean.TRUE,
                codeCommit, 3, ChangedCountSource.COLUMN, Boolean.TRUE, "张开发", AUTHOR_EMAIL, Boolean.TRUE, null,
                700L, MergedStageEnum.UNIT_TEST_VERIFY, Instant.parse("2026-11-20T11:00:00Z"),
                codeCommit, buildInfoCommit,
                TestReportIngest.Ownership.VERIFIED, TestReportIngest.Basis.PLATFORM,
                TestReportIngest.ReceiptState.PASS,
                // report_commit 与 codeCommit 分开，让 SAME_COMMIT 这条短路不抢在前面
                REPORT, Boolean.TRUE, DIR + "/jacoco.xml", "VERIFIED：3 份文件与上传件 sha256 一致",
                AncestryState.SAME_COMMIT, "同一个提交",
                Boolean.TRUE, List.of(), null, null);
    }
}
