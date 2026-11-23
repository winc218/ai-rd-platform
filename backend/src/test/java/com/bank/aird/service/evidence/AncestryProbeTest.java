package com.bank.aird.service.evidence;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.evidence.EvidenceAssessment;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.AncestryState;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.EvidenceLevel;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import com.bank.aird.service.report.TestReportIngestService;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * E4 祖先探测（V41 / T04）：<b>从接收报告到等级结论的整条链</b>。
 *
 * <p>七条判据里最要紧的是第 6 条（反向断言）：<b>compare 的差异文件数不能当方向用</b>。
 * compare 算的是「两点之间有哪些不同」，报告比代码<b>早</b>时照样返回一堆 diff；
 * 拿差异非空判「报告在后」，会在方向完全相反的情况下给出 E4，界面上还带着一堆"证据"（文件列表），
 * 比没有证据更糟。所以这里专门构造「100 个文件差异 + 方向未知」并要求结论仍是 E3。</p>
 *
 * <p><b>平台差异如实保留</b>：GitHub 能答（status），GitLab 不能（compare 无此字段）。
 * 同一个需求换个托管平台等级不同，这是事实；抹平它才是问题。</p>
 */
@SpringBootTest
@Transactional
class AncestryProbeTest {

    private static final String CODE = "c0de1111aaaa2222bbbb3333cccc4444dddd5555";
    private static final String REPORT = "rep07777eeee8888ffff9999aaaa0000bbbb1111";
    private static final String DIR = ".aird/reports/unit-test";
    private static final String AUTHOR_EMAIL = "ancestry@abc-bank.com";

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

    private record Fixture(Repo repo, Requirement requirement, int changedFileCount) {
    }

    private Fixture fixture(String provider, String tag, int changedFileCount) {
        Repo repo = new Repo();
        repo.setId(idGenerator.nextId());
        repo.setProvider(provider);
        repo.setName("祖先仓库" + repo.getId());
        repo.setRepoKey((("GITHUB".equals(provider) ? "owner/" : "") + "ancestry-" + tag + "-" + repo.getId()));
        repo.setGitlabUrl("http://git.intra/x/ancestry.git");
        repo.setResponsibility("祖先探测用例");
        repo = repoRepository.save(repo);

        Requirement req = new Requirement();
        req.setId(idGenerator.nextId());
        req.setCode("REQ-ANC-" + tag + "-" + req.getId());
        req.setTitle("祖先探测用例 " + tag);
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
        record.setDiffSummary("变更文件数：" + changedFileCount);
        record.setChangedFileCount(changedFileCount);
        record.setPassed(true);
        record.setOperator("张开发");
        record.setVerifyTime(Instant.now());
        record.setAuthorName("张开发");
        record.setAuthorEmail(AUTHOR_EMAIL);
        record.setIdentityMatched(Boolean.TRUE);
        verifyRecordRepository.saveAndFlush(record);

        return new Fixture(repo, req, changedFileCount);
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

    /** 把上传件原样放进「报告所在提交」的约定目录（= 客户 CI 把报告提交进仓库）。 */
    private void seedTree(Fixture f, String reportCommit, Map<String, byte[]> files) {
        Map<String, byte[]> tree = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            tree.put(DIR + "/" + e.getKey(), e.getValue());
        }
        byte[] zip = zip("proj-" + reportCommit, tree);
        if (isGitHub(f.repo())) {
            gitHubApiClient.simulateMockArchive(f.repo().getRepoKey(), reportCommit, zip);
        } else {
            gitLabApiClient.simulateMockArchive(f.repo().getRepoKey(), reportCommit, zip);
        }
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

    private static boolean isGitHub(Repo repo) {
        return "GITHUB".equalsIgnoreCase(repo.getProvider());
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

    // ---------- 判据①：ahead → E4，理由带两个短 sha ----------

    @Test
    @DisplayName("① GitHub status=ahead → E4，理由里含报告提交与代码提交的短 sha")
    void descendantOnGitHubReachesE4() {
        Fixture f = fixture("GITHUB", "ahead", 3);
        Map<String, byte[]> files = uploaded(REPORT);
        seedTree(f, REPORT, files);
        // 用上游原样的 status 播种：这样 status → 祖先关系的那段映射也在本用例的执行路径上
        gitHubApiClient.simulateMockStatus(f.repo().getRepoKey(), CODE, REPORT,
                List.of("a/A.java", "b/B.java"), "ahead");

        TestReportIngest row = ingest(f, files);

        assertEquals(Boolean.TRUE, row.getReportTreeVerified(), row.getReportTreeNote());
        assertEquals(REPORT, row.getReportCommit(), "报告所在提交来自 CI 的声明 + 逐字节对账");
        assertEquals(AncestryState.DESCENDANT, row.getAncestryState());
        assertTrue(row.getAncestryNote().contains(CODE.substring(0, 7)), row.getAncestryNote());
        assertTrue(row.getAncestryNote().contains(REPORT.substring(0, 7)), row.getAncestryNote());

        EvidenceAssessment a = assess(f);
        assertEquals(EvidenceLevel.E4, a.level(), a.nextLevelBlockerText());
        String reasons = String.join(" | ", a.reasons());
        assertTrue(reasons.contains(CODE.substring(0, 7)), "理由要带代码提交短 sha：" + reasons);
        assertTrue(reasons.contains(REPORT.substring(0, 7)), "理由要带报告提交短 sha：" + reasons);
    }

    // ---------- 判据②：behind / diverged → E3 ----------

    @Test
    @DisplayName("② behind / diverged → 仍是 E3，理由 ANCESTRY_NOT_DESCENDANT")
    void notDescendantStaysAtE3() {
        for (String tag : List.of("behind", "diverged")) {
            Fixture f = fixture("GITHUB", tag, 3);
            Map<String, byte[]> files = uploaded(REPORT);
            seedTree(f, REPORT, files);
            // behind 与 diverged 在上游是两个不同的 status，但结论同一个：都不是后代。
            // 按 status 播种 → 两个取值各自都要经过一次真实映射。
            gitHubApiClient.simulateMockStatus(f.repo().getRepoKey(), CODE, REPORT, List.of(), tag);

            TestReportIngest row = ingest(f, files);

            assertEquals(AncestryState.NOT_DESCENDANT, row.getAncestryState(), tag);
            EvidenceAssessment a = assess(f);
            assertEquals(EvidenceLevel.E3, a.level(), tag + "：" + a.nextLevelBlockerText());
            assertEquals("E4_ANCESTRY_NOT_DESCENDANT", a.nextLevelBlockerCode(), tag);
        }
    }

    // ---------- 判据③：identical / 同一提交 → E3，不硬说「报告在后」 ----------

    @Test
    @DisplayName("③ 上游 status=identical → E3 + SAME_COMMIT_NO_ORDERING（同一提交谈不上先后）")
    void identicalCannotClaimOrdering() {
        Fixture f = fixture("GITHUB", "identical", 3);
        Map<String, byte[]> files = uploaded(REPORT);
        seedTree(f, REPORT, files);
        // 上游把两个不同 sha 判成 identical（数据异常也要按它说）：结论只能是 E3
        gitHubApiClient.simulateMockStatus(f.repo().getRepoKey(), CODE, REPORT, List.of(), "identical");

        TestReportIngest row = ingest(f, files);

        assertEquals(AncestryState.SAME_COMMIT, row.getAncestryState());
        assertEquals(EvidenceLevel.E3, assess(f).level());
        assertEquals("E4_SAME_COMMIT", assess(f).nextLevelBlockerCode());
    }

    @Test
    @DisplayName("③ 未声明报告提交 → report_commit == code_commit → E3，且<不>发起 compare 调用")
    void sameCommitShortCircuitsWithoutCallingUpstream() {
        Fixture f = fixture("GITHUB", "same", 3);
        Map<String, byte[]> files = uploaded(null);
        seedTree(f, CODE, files);
        int before = gitHubApiClient.callLog().size();

        TestReportIngest row = ingest(f, files);

        assertEquals(CODE, row.getReportCommit(), "没声明就按代码提交取树（与 V40 口径一致）");
        assertEquals(AncestryState.SAME_COMMIT, row.getAncestryState());
        assertEquals(EvidenceLevel.E3, assess(f).level());
        assertEquals("E4_SAME_COMMIT", assess(f).nextLevelBlockerCode());

        List<String> newCalls = gitHubApiClient.callLog().subList(before, gitHubApiClient.callLog().size());
        assertFalse(newCalls.stream().anyMatch(c -> c.startsWith("compare ")),
                "同一个提交没有先后可比，不必再打一次上游：" + newCalls);
    }

    // ---------- 判据④：GitLab 恒 UNSUPPORTED，且不多发请求 ----------

    @Test
    @DisplayName("④ GitLab → E3 + ANCESTRY_UNSUPPORTED；只调一次 compare，不碰 merge_base")
    void gitlabIsUnsupportedAndCostsOneCall() {
        Fixture f = fixture("GITLAB", "gitlab", 3);
        Map<String, byte[]> files = uploaded(REPORT);
        seedTree(f, REPORT, files);
        // compare(代码提交 → 报告提交) 在 GitLab 上是**成功**的（能拿到 diffs），
        // 只是响应里没有方向信息。播种它，测的才是"调用成功但答不出来"这个真实形状。
        gitLabApiClient.simulateMockCompare(f.repo().getRepoKey(), CODE, REPORT, List.of("a/A.java"));
        int before = gitLabApiClient.callLog().size();

        TestReportIngest row = ingest(f, files);

        assertEquals(AncestryState.UNSUPPORTED, row.getAncestryState(), row.getAncestryNote());
        assertEquals(EvidenceLevel.E3, assess(f).level());
        assertEquals("E4_ANCESTRY_UNSUPPORTED_PLATFORM", assess(f).nextLevelBlockerCode(),
                "平台没有这项能力：导出件的理由列要如实写这一条");

        List<String> newCalls = gitLabApiClient.callLog().subList(before, gitLabApiClient.callLog().size());
        long compareCalls = newCalls.stream().filter(c -> c.startsWith("compare ")).count();
        assertEquals(1, compareCalls, "祖先探测只该发一次 compare：" + newCalls);
        assertFalse(newCalls.stream().anyMatch(c -> c.contains("merge_base")),
                "本期不做 merge_base（那是新能力）：" + newCalls);
    }

    // ---------- 判据⑤：compare 5xx → UNKNOWN，且文案不带方向 ----------

    @Test
    @DisplayName("⑤ compare 5xx → E3 + UNKNOWN；说明里不出现「在先 / 在后」这类方向词")
    void compareFailureIsUnknownWithoutDirection() {
        Fixture f = fixture("GITHUB", "fail", 3);
        Map<String, byte[]> files = uploaded(REPORT);
        seedTree(f, REPORT, files);
        gitHubApiClient.simulateMockCompareFailure(f.repo().getRepoKey(), CODE, REPORT, "上游 500");

        TestReportIngest row = ingest(f, files);

        assertEquals(AncestryState.UNKNOWN, row.getAncestryState());
        assertNotNull(row.getAncestryNote());
        assertFalse(row.getAncestryNote().contains("在先"), "不知道方向就不许说方向：" + row.getAncestryNote());
        assertFalse(row.getAncestryNote().contains("在后"), "不知道方向就不许说方向：" + row.getAncestryNote());
        assertTrue(row.getAncestryNote().contains("方向未知"), row.getAncestryNote());

        assertEquals(EvidenceLevel.E3, assess(f).level());
        assertEquals("E4_ANCESTRY_UNKNOWN", assess(f).nextLevelBlockerCode());
    }

    // ---------- 判据⑥：反向断言（最重要） ----------

    @Test
    @DisplayName("⑥ 100 个文件差异但方向未知 → 仍是 E3，不是 E4")
    void manyChangedFilesCannotStandInForDirection() {
        Fixture f = fixture("GITHUB", "manys", 100);
        Map<String, byte[]> files = uploaded(REPORT);
        seedTree(f, REPORT, files);
        List<String> hundred = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            hundred.add("src/main/java/F" + i + ".java");
        }
        // 差异一大堆，方向未知——这正是「用差异非空判方向」会栽的那个形状
        gitHubApiClient.simulateMockAncestry(f.repo().getRepoKey(), CODE, REPORT, hundred,
                AncestryState.UNKNOWN);

        TestReportIngest row = ingest(f, files);

        assertEquals(AncestryState.UNKNOWN, row.getAncestryState());
        EvidenceAssessment a = assess(f);
        assertEquals(EvidenceLevel.E3, a.level(),
                "差异 100 个文件也不等于方向：compare 与方向无关");
        assertEquals("E4_ANCESTRY_UNKNOWN", a.nextLevelBlockerCode());
        assertEquals("100", a.facts().get("changedFileCount"), "这 100 个差异确实存在，但它不回答谁在前");
    }

    @Test
    @DisplayName("没做 E3（树对不上）→ 不探测祖先，两列留空，停在 E2 + 上传通道")
    void withoutE3NoAncestryProbe() {
        Fixture f = fixture("GITHUB", "notree", 3);
        Map<String, byte[]> files = uploaded(REPORT);
        // 不播种树归档 → 拿不到报告所在提交
        int before = gitHubApiClient.callLog().size();

        TestReportIngest row = ingest(f, files);

        assertNull(row.getReportCommit());
        assertNull(row.getAncestryState(), "没探测就是 null，不许写成 UNKNOWN（那是「查过了，方向未知」）");
        assertNull(row.getAncestryNote());
        EvidenceAssessment a = assess(f);
        assertEquals(EvidenceLevel.E2, a.level());
        // E3 没成立的具体理由取决于树对账落在哪一态（NOT_FOUND / MISMATCH / READ_FAILED…），
        // 本用例只关心「E3 家族」——重点是方向根本没被探测。
        assertTrue(a.nextLevelBlockerCode().startsWith("E3_"), a.nextLevelBlockerCode());
        assertFalse(gitHubApiClient.callLog().subList(before, gitHubApiClient.callLog().size()).stream()
                .anyMatch(c -> c.startsWith("compare ")), "连 E3 都没成立，不该有方向判断的调用");
    }
}
