package com.bank.aird.service.codegen;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.evidence.EvidenceAssessment;
import com.bank.aird.dto.evidence.EvidenceFacts;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.entity.User;
import com.bank.aird.enums.EvidenceLevel;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.evidence.EvidenceFactsCollector;
import com.bank.aird.service.evidence.EvidenceLevelResolver;
import com.bank.aird.service.report.TestReportIngestService;
import com.bank.aird.service.repo.RepoService;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D4 处置：回查通过时把「<b>本次实际被验的 sha</b>」补写进 {@code code_gen_task.commit_sha}。
 *
 * <p><b>为什么这不是个"顺手补个字段"的小改动</b>：模式B（手工登记分支）从不写 {@code commit_sha}，
 * 而 {@code TestReportIngestService.latestPlatformCommit()} 正是读这一列 —— 于是模式B 的需求上传报告时
 * 永远拿不到 platformCommit，报告的归属只能是「自证」，E3/E4 对它们<b>永久不可达</b>。
 * 缺的是数据源的一环，不是等级算法。</p>
 *
 * <p><b>「事实补齐后重新计算」不等于「历史自动升级」——两者必须能区分</b>：</p>
 * <ul>
 *   <li>回写前已经落库的那份报告，{@code ownership} 仍然是 {@code SELF_DECLARED}，
 *       等级<b>不会</b>因为回写而变高（下面的用例断言了这一点）；</li>
 *   <li>回写后<b>新接收</b>的报告才拿得到 {@code platformCommit}，才可能走到 E3。</li>
 * </ul>
 * <p>换句话说：回写改的是「以后的事实收集」，「过去那条记录」不会被追认。</p>
 */
@SpringBootTest
@Transactional
class CommitShaBackfillTest {

    private static final String BASE_SHA = "aaaa1111bbbb2222cccc3333dddd4444eeee5555";
    private static final String FEATURE_SHA = "1234abcd5678ef9012345678abcdef9012345678";
    private static final String AUTHOR_EMAIL = "backfill@abc-bank.com";
    private static final String DIR = ".aird/reports/unit-test";

    @Autowired
    private LocalAgentGenCoordinator coordinator;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private IdGenerator idGenerator;
    @Autowired
    private TestReportIngestService ingestService;
    @Autowired
    private TestReportIngestRepository ingestRepository;
    @Autowired
    private EvidenceFactsCollector factsCollector;
    @Autowired
    private EvidenceLevelResolver resolver;

    // ---------- 夹具 ----------

    private User leader(String email) {
        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail(email);
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("backfill-git");
        return userRepository.save(dev);
    }

    private Repo repo(String key, User owner) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, owner == null ? null : owner.getId()));
    }

    private Requirement requirement(String tag) {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-BACKFILL-" + tag + "-" + r.getId());
        r.setTitle("回写 sha 用例 " + tag);
        r.setStatus(RequirementStatus.CODE_GEN_REVIEWING);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private void link(Long requirementId, Long repoId) {
        ReqRepoLink link = new ReqRepoLink();
        link.setId(idGenerator.nextId());
        link.setRequirementId(requirementId);
        link.setRepoId(repoId);
        link.setSource(LinkSource.MANUAL);
        link.setCreatedAt(Instant.now());
        link.setUpdatedAt(Instant.now());
        reqRepoLinkRepository.save(link);
    }

    private String projectRef(Repo repo) {
        return repo.getProjectId() != null && !repo.getProjectId().isBlank()
                ? repo.getProjectId() : repo.getRepoKey();
    }

    /** 模式B 走到「回查通过」为止（登记分支 → 平台回查，全程不写 commit_sha）。 */
    private CodeGenTask runModeBUntilVerified(String tag) {
        User leader = leader(AUTHOR_EMAIL);
        Repo repo = repo("backfill-" + tag, leader);
        gitLabApiClient.simulateMockBranch(projectRef(repo), "main", BASE_SHA);
        Requirement req = requirement(tag);
        link(req.getId(), repo.getId());

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName()).get(0);
        String branch = "feature/" + req.getCode();
        coordinator.registerBranch(task.getId(), branch, leader.getId(), leader.getName());
        gitLabApiClient.simulateMockCommit(projectRef(repo), FEATURE_SHA, branch,
                "张开发", AUTHOR_EMAIL, "张开发", AUTHOR_EMAIL, "feat: x", List.of("a/A.java", "b/B.java"));
        // 有基线就会被按「基线 → head」比较（V37 的正路）：不播种 compare 就等于「读不出来」→ 回查不通过
        gitLabApiClient.simulateMockCompare(projectRef(repo), BASE_SHA, FEATURE_SHA,
                List.of("a/A.java", "b/B.java"));
        return coordinator.confirmLocal(task.getId(), branch, leader.getId(), leader.getName());
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] zip(Map<String, byte[]> files) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : files.entrySet()) {
                zos.putNextEntry(new ZipEntry("proj-sha/" + e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    private TestReportIngest ingestReview(Long requirementId, Long actorId) {
        List<TestReportIngestService.UploadedFile> files = List.of(
                new TestReportIngestService.UploadedFile("build-info.json",
                        utf8("{\"commitSha\":\"" + FEATURE_SHA + "\"}")),
                new TestReportIngestService.UploadedFile("jacoco.xml", utf8("<report name=\"d\"/>")),
                new TestReportIngestService.UploadedFile("TEST-Demo.xml", utf8("<testsuite tests=\"2\"/>")));
        TestReportIngest row = ingestService.ingest(requirementId,
                new TestReportIngestService.Command(MergedStageEnum.UNIT_TEST_VERIFY, FEATURE_SHA, actorId, "张开发"),
                files);
        ingestRepository.flush();
        return row;
    }

    // ---------- 判据：回写只填空列 ----------

    @Test
    @DisplayName("模式B：回查通过后 commit_sha 被补写成「本次实际被验的 sha」")
    void blankCommitShaIsFilledOnPass() {
        CodeGenTask verified = runModeBUntilVerified("fill");

        assertEquals(FEATURE_SHA, verified.getCommitSha(),
                "模式B 从不写这一列，回查通过时补上——否则报告归属永远只能自证");
    }

    @Test
    @DisplayName("已有值且与本次验到的不一致 → 不覆盖，只留说明（改历史比缺数据更糟）")
    void differentShaIsNeverOverwritten() {
        LocalAgentGenCoordinator.CommitShaDecision same =
                LocalAgentGenCoordinator.decideCommitSha(FEATURE_SHA, FEATURE_SHA);
        assertNull(same.write(), "同一个 sha 不必重写");
        assertNull(same.note(), "同一个 sha 不必解释");

        LocalAgentGenCoordinator.CommitShaDecision blank =
                LocalAgentGenCoordinator.decideCommitSha(null, FEATURE_SHA);
        assertEquals(FEATURE_SHA, blank.write(), "列为空才写");

        LocalAgentGenCoordinator.CommitShaDecision conflict =
                LocalAgentGenCoordinator.decideCommitSha(BASE_SHA, FEATURE_SHA);
        assertNull(conflict.write(), "不一致时绝不覆盖：覆盖会让此前基于旧值归属的报告凭空失效");
        assertNotNull(conflict.note());
        assertTrue(conflict.note().contains("未覆盖"), conflict.note());
        assertTrue(conflict.note().contains(BASE_SHA.substring(0, 7)), conflict.note());
        assertTrue(conflict.note().contains(FEATURE_SHA.substring(0, 7)), conflict.note());

        LocalAgentGenCoordinator.CommitShaDecision unread =
                LocalAgentGenCoordinator.decideCommitSha(null, null);
        assertNull(unread.write(), "没读到 sha 就什么都不写（不许猜）");
    }

    // ---------- 判据：回写是「事实补齐后重新计算」，不是「历史自动升级」 ----------

    @Test
    @DisplayName("回写前落库的报告仍按旧事实判（不追认）；回写后新收的报告才拿得到 codeCommit")
    void backfillChangesFutureFactsButNotPastRows() {
        User leader = leader(AUTHOR_EMAIL);
        Repo repo = repo("backfill-history", leader);
        gitLabApiClient.simulateMockBranch(projectRef(repo), "main", BASE_SHA);
        Requirement req = requirement("history");
        link(req.getId(), repo.getId());
        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName()).get(0);
        String branch = "feature/" + req.getCode();
        coordinator.registerBranch(task.getId(), branch, leader.getId(), leader.getName());

        // ① 回写之前收一份报告：平台这一列还是空 → 归属只能自证，树对账无从取起（不知道该去哪个仓库的哪个提交取）
        TestReportIngest before = ingestReview(req.getId(), leader.getId());
        assertEquals(TestReportIngest.Basis.SELF_DECLARED, before.getOwnershipBasis(),
                "平台没有提交记录时，报告只能算自证");
        assertNull(before.getReportTreeVerified(), "连仓库都定位不到，就不该假装做过对账");

        EvidenceFacts factsBefore = factsCollector.collect(req.getId(), MergedStageEnum.UNIT_TEST_VERIFY);
        assertNull(factsBefore.codeCommit(), "回写前平台并不知道这条需求的提交是什么");

        // ② 回查通过 → 回写
        gitLabApiClient.simulateMockCommit(projectRef(repo), FEATURE_SHA, branch,
                "张开发", AUTHOR_EMAIL, "张开发", AUTHOR_EMAIL, "feat: y", List.of("a/A.java", "b/B.java"));
        gitLabApiClient.simulateMockCompare(projectRef(repo), BASE_SHA, FEATURE_SHA,
                List.of("a/A.java", "b/B.java"));
        coordinator.confirmLocal(task.getId(), branch, leader.getId(), leader.getName());

        CodeGenTask reloaded = codeGenTaskRepository.findById(task.getId()).orElseThrow();
        assertEquals(FEATURE_SHA, reloaded.getCommitSha(), "回查通过要把实际验到的 sha 补上");

        // ③ 事实补齐后**重新计算**：同一条需求现在能拿到 codeCommit（这不是「那条旧报告被升级了」）
        EvidenceFacts factsAfter = factsCollector.collect(req.getId(), MergedStageEnum.UNIT_TEST_VERIFY);
        assertEquals(FEATURE_SHA, factsAfter.codeCommit(), "事实补齐后重新收集，codeCommit 就有了");

        TestReportIngest oldRow = ingestRepository.findById(before.getId()).orElseThrow();
        assertEquals(TestReportIngest.Basis.SELF_DECLARED, oldRow.getOwnershipBasis(),
                "旧行的归属凭据**不会**被追认：改历史就是让审计链断掉");
        assertNull(oldRow.getReportTreeVerified(), "旧行也没做过对账，这一格永远是空的");

        EvidenceAssessment oldAssess = resolver.assess(factsAfter);
        assertEquals(EvidenceLevel.E2, oldAssess.level(),
                "旧报告仍停在 E2（没做过树对账）：回写不是升级，只是让以后的报告有归属可用");
        assertEquals("E3_REPORT_UPLOAD_ONLY", oldAssess.nextLevelBlockerCode());
    }

    @Test
    @DisplayName("回写之后新收的报告能拿到 platformCommit，并随树对账走到 E3")
    void afterBackfillANewReportCanReachE3() {
        CodeGenTask verified = runModeBUntilVerified("after");
        String branch = verified.getBranchName();
        Repo repo = repoService.getOrThrow(verified.getRepoId());
        assertNotNull(branch);

        assertEquals(FEATURE_SHA, verified.getCommitSha());

        // 客户 CI 把报告提交进约定路径
        Map<String, byte[]> tree = new LinkedHashMap<>();
        tree.put(DIR + "/build-info.json", utf8("{\"commitSha\":\"" + FEATURE_SHA + "\"}"));
        tree.put(DIR + "/jacoco.xml", utf8("<report name=\"d\"/>"));
        tree.put(DIR + "/TEST-Demo.xml", utf8("<testsuite tests=\"2\"/>"));
        gitLabApiClient.simulateMockArchive(projectRef(repo), FEATURE_SHA, zip(tree));

        TestReportIngest row = ingestReview(verified.getRequirementId(), verified.getLeaderId());

        assertEquals(TestReportIngest.Basis.PLATFORM, row.getOwnershipBasis(),
                "回写之后平台能记起这条需求的提交，报告归属才有外部锚点");
        assertEquals(Boolean.TRUE, row.getReportTreeVerified(), row.getReportTreeNote());

        EvidenceAssessment assessment =
                resolver.assess(factsCollector.collect(verified.getRequirementId(), MergedStageEnum.UNIT_TEST_VERIFY));
        assertEquals(EvidenceLevel.E3, assessment.level(), assessment.nextLevelBlockerText());
    }
}
