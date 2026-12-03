package com.bank.aird.service.evidence;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.evidence.EvidenceAssessment;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.EvidenceLevel;
import com.bank.aird.enums.IdentityAnchor;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.RequirementRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * T02 事实收集器：<b>只读库</b>——零外部调用、零写入。
 *
 * <p><b>为什么这两条要用测试钉住</b>：等级是派生量。一旦收集器里混进一次 {@code getCommit}，
 * 需求详情页刷新一次就会打 8 次外部调用；GitLab 限流之后整页会挂，而报错看起来像"等级算不出来"。
 * 写入同理：读接口写 audit_log 会刷爆日志，写业务表则会让"派生量"变成"事实"，以后谁也说不清
 * 那条数据是谁写的。</p>
 *
 * <p><b>为什么用 {@code @MockBean} 换掉两个客户端</b>：只有换成 mock 才能证明"一次都没调用"。
 * 真实客户端被调用不会报错，只会变慢——这种缺陷不会自己暴露。</p>
 */
@SpringBootTest
@Transactional
class EvidenceFactsCollectorTest {

    @Autowired
    private EvidenceFactsCollector collector;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private CodeGenVerifyRecordRepository verifyRecordRepository;
    @Autowired
    private IdGenerator idGenerator;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private GitLabApiClient gitLabApiClient;
    @MockBean
    private GitHubApiClient gitHubApiClient;

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-EVID-" + r.getId());
        r.setTitle("证据等级用例");
        r.setStatus(RequirementStatus.CODE_GEN_REVIEWING);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private CodeGenTask task(Requirement req, Long repoId, String commitSha) {
        CodeGenTask t = new CodeGenTask();
        t.setId(idGenerator.nextId());
        t.setRequirementId(req.getId());
        t.setMode(CodeGenMode.LOCAL);
        t.setStatus(CodeGenStatus.VERIFIED);
        t.setRepoId(repoId);
        t.setBranchName("feature/" + req.getCode());
        t.setCommitSha(commitSha);
        t.setCreatedAt(Instant.now());
        t.setUpdatedAt(Instant.now());
        // saveAndFlush：同一用例里要拿 JdbcTemplate 读 updated_at，未 flush 时读不到（EmptyResult）
        return codeGenTaskRepository.saveAndFlush(t);
    }

    /**
     * 造一条路径C 形态的任务：平台生成产物、<b>不代推送</b>，终态可以是 {@code FAILED}。
     *
     * <p>用它与 {@link #task} 区分开：那个造的是模式B（LOCAL + VERIFIED），
     * 靠「回查通过状态」就能被选中，测不到「已核对提交」这一档。</p>
     */
    private CodeGenTask platformTask(Requirement req, Long repoId, String commitSha, CodeGenStatus status) {
        CodeGenTask t = new CodeGenTask();
        t.setId(idGenerator.nextId());
        t.setRequirementId(req.getId());
        t.setMode(CodeGenMode.PLATFORM);
        t.setStatus(status);
        t.setRepoId(repoId);
        t.setBranchName("feature/" + req.getCode());
        t.setCommitSha(commitSha);
        t.setCreatedAt(Instant.now());
        t.setUpdatedAt(Instant.now());
        return codeGenTaskRepository.saveAndFlush(t);
    }

    private CodeGenVerifyRecord verifyRecord(CodeGenTask task, Integer changedFileCount, boolean passed) {        CodeGenVerifyRecord r = new CodeGenVerifyRecord();
        r.setId(idGenerator.nextId());
        r.setCodeGenTaskId(task.getId());
        r.setRepoId(task.getRepoId());
        r.setBranchName(task.getBranchName());
        r.setBranchExists(true);
        r.setCommitExists(true);
        r.setHeadCommit(task.getCommitSha());
        r.setDiffSummary("变更文件数：" + (changedFileCount == null ? "未知（未读取）" : changedFileCount));
        r.setChangedFileCount(changedFileCount);
        r.setPassed(passed);
        r.setOperator("张开发");
        r.setVerifyTime(Instant.now());
        r.setAuthorName("张开发");
        r.setAuthorEmail("zhang@abc-bank.com");
        r.setIdentityMatched(passed ? Boolean.TRUE : null);
        verifyRecordRepository.save(r);
        return r;
    }

    @Test
    @DisplayName("⑤ 用整数列判 E2；identity_matched=true → A1")
    void codeGenStageUsesIntegerColumnAndA1() {
        Requirement req = requirement();
        CodeGenTask task = task(req, 1L, "commit1234");
        verifyRecord(task, 6, true);

        Map<MergedStageEnum, EvidenceAssessment> all = collector.collectAll(req.getId());
        EvidenceAssessment codeGen = all.get(MergedStageEnum.CODE_GEN_REVIEW);

        assertEquals(EvidenceLevel.E2, codeGen.level(), codeGen.nextLevelBlockerText());
        assertTrue(codeGen.levelStatement().contains("6"), codeGen.levelStatement());
        assertEquals(IdentityAnchor.A1, codeGen.anchor());
    }

    @Test
    @DisplayName("历史行（列=null，passed=true）→ E2 且来源标 IMPLIED_BY_PASSED")
    void historicalRowImpliesFromPassed() {
        Requirement req = requirement();
        CodeGenTask task = task(req, 1L, "commit1234");
        verifyRecord(task, null, true);

        EvidenceAssessment codeGen = collector.collectAll(req.getId()).get(MergedStageEnum.CODE_GEN_REVIEW);
        assertEquals(EvidenceLevel.E2, codeGen.level());
        assertEquals("IMPLIED_BY_PASSED", codeGen.facts().get("changedCountSource"),
                "导出件必须能看出这个数是推出来的：" + codeGen.facts());
    }

    @Test
    @DisplayName("历史行（列=null，passed=false）→ E1（不是 E0，也不是 E2）")
    void historicalFailedRowIsE1() {
        Requirement req = requirement();
        CodeGenTask task = task(req, 1L, "commit1234");
        verifyRecord(task, null, false);

        EvidenceAssessment codeGen = collector.collectAll(req.getId()).get(MergedStageEnum.CODE_GEN_REVIEW);
        assertEquals(EvidenceLevel.E1, codeGen.level());
        assertEquals("E2_UNKNOWN_CHANGED_COUNT", codeGen.nextLevelBlockerCode());
    }

    @Test
    @DisplayName("隔离后多产物：证据挂「已核对通过」那份，不挂 id 更大的空任务")
    void evidenceFollowsVerifiedCommitNotNewestTask() {
        Requirement req = requirement();
        // A：路径C 形态——平台侧终态 FAILED（不代推送），人已提交并回查通过。
        //    **刻意不用 task() 那个 helper**：它造的是 LOCAL + VERIFIED，
        //    那样 A 靠着「模式B 回查通过」也能被选中，这条用例就测不到「已核对提交」这一档了
        //    （变异验证：把 VERIFIED_COMMIT 判据整段关掉，用例仍然绿）。
        CodeGenTask verified = platformTask(req, 1L, "oldsha1111", CodeGenStatus.FAILED);
        verifyRecord(verified, 6, true);
        // B：同仓库后来另一个人又发起一次，id 更大，**也填了提交 sha**，但平台从未核对过。
        //    必须让它也有 sha：否则 A 靠「有提交」这一档就能赢，测不到「核对过」这一档
        //    （变异验证：关掉 VERIFIED_COMMIT 判据后，B 无 sha 时用例仍然绿）。
        platformTask(req, 1L, "newsha2222", CodeGenStatus.FAILED);

        EvidenceAssessment codeGen = collector.collectAll(req.getId()).get(MergedStageEnum.CODE_GEN_REVIEW);

        // ★ 改动前这里取 id 最大的那条（B），于是 codeCommit 变成空、等级从 E2 掉到 E0，
        //   而界面上没有任何一处会说「你看错人了」。
        assertEquals("oldsha1111", codeGen.facts().get("codeCommit"),
                "证据链必须挂已核对那份的提交：" + codeGen.facts());
        assertEquals(EvidenceLevel.E2, codeGen.level(), codeGen.nextLevelBlockerText());
    }

    @Test
    @DisplayName("什么都没做的需求：① 无产物 → E0；⑧ 无依赖 → E1")
    void bareRequirementIsMostlyE0() {
        Requirement req = requirement();

        Map<MergedStageEnum, EvidenceAssessment> all = collector.collectAll(req.getId());
        assertEquals(8, all.size(), "8 个阶段必须齐全（缺一个前端就少一行）");
        assertEquals(EvidenceLevel.E0, all.get(MergedStageEnum.REQUIREMENT_REVIEW).level());
        assertEquals(IdentityAnchor.A0, all.get(MergedStageEnum.REQUIREMENT_REVIEW).anchor());
        assertEquals(EvidenceLevel.E1, all.get(MergedStageEnum.TEST_REPORT).level());
    }

    @Test
    @DisplayName("判据⑤：查询证据等级零外部调用（两个 Git 客户端一次都没碰）")
    void noExternalCalls() {
        Requirement req = requirement();
        CodeGenTask task = task(req, 1L, "commit1234");
        verifyRecord(task, 6, true);

        collector.collectAll(req.getId());
        collector.collect(req.getId(), MergedStageEnum.UNIT_TEST_VERIFY);

        verifyNoInteractions(gitLabApiClient);
        verifyNoInteractions(gitHubApiClient);
    }

    @Test
    @DisplayName("判据⑥：查询证据等级零写入（关键表 updated_at 与 audit_log 行数不变）")
    void noWrites() {
        Requirement req = requirement();
        CodeGenTask task = task(req, 1L, "commit1234");
        verifyRecord(task, 6, true);

        int auditsBefore = countRows("select count(*) from audit_log");
        Object taskUpdatedBefore = jdbcTemplate.queryForObject(
                "select updated_at from code_gen_task where id = ?", Object.class, task.getId());
        Object reqUpdatedBefore = jdbcTemplate.queryForObject(
                "select updated_at from requirement where id = ?", Object.class, req.getId());

        collector.collectAll(req.getId());

        assertEquals(auditsBefore, countRows("select count(*) from audit_log"), "读等级不许写审计");
        assertEquals(taskUpdatedBefore, jdbcTemplate.queryForObject(
                "select updated_at from code_gen_task where id = ?", Object.class, task.getId()));
        assertEquals(reqUpdatedBefore, jdbcTemplate.queryForObject(
                "select updated_at from requirement where id = ?", Object.class, req.getId()));
    }

    @Test
    @DisplayName("collectAll 的 8 条结论都带非空文案（界面直接渲染，缺一句就是空白）")
    void everyAssessmentHasStatements() {
        Requirement req = requirement();
        List<EvidenceAssessment> list = collector.flatten(collector.collectAll(req.getId()));
        assertEquals(8, list.size());
        for (EvidenceAssessment a : list) {
            assertNotNull(a.level());
            assertNotNull(a.anchor());
            assertTrue(a.levelStatement() != null && !a.levelStatement().isBlank(), a.stage() + " 缺等级文案");
            assertTrue(a.anchorStatement() != null && !a.anchorStatement().isBlank(), a.stage() + " 缺身份文案");
            assertTrue(a.nextLevelBlockerText() != null && !a.nextLevelBlockerText().isBlank(),
                    a.stage() + " 缺「为什么不是上一档」");
        }
    }

    private int countRows(String sql) {
        Integer n = jdbcTemplate.queryForObject(sql, Integer.class);
        return n == null ? 0 : n;
    }
}
