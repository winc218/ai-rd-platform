package com.bank.aird.service.codegen;

import com.bank.aird.ai.AiGateway;
import com.bank.aird.ai.AiMode;
import com.bank.aird.ai.AiResult;
import com.bank.aird.ai.AiRunMeta;
import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.codegen.CodeGenArtifactsRejectedVO;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.SourceEnum;
import com.bank.aird.infra.CommitPublisher;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.identity.CommitIdentity;
import com.bank.aird.service.identity.GitCredentialService;
import com.bank.aird.service.identity.PushCredential;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 路径闸门把一批文件打回时，「哪几个文件、为什么」必须能事后查回来。
 *
 * <p><b>为什么这条要单独钉死</b>：在本次之前，{@link ArtifactGateBlockedException#rejected()} 的明细
 * 只活在异常对象里，任务一旦失败，页面上只剩一句「模型产出 N 个文件，其中 M 个无法安全提交」。
 * 用户既不知道要改哪个文件，也无从判断到底是模型乱来还是闸门规则误伤——后者要修的是规则，
 * 而不是放宽闸门。没有明细，这两种情况在外部观察者眼里一模一样。</p>
 *
 * <p><b>四件事，每件都对应一种「页面会骗人」的形态：</b></p>
 * <ol>
 *   <li>闸门阻断 → 明细落库，且可只读回查（原文路径 + 理由都要在）；</li>
 *   <li>{@code errorMessage} 仍是一句话：明细不许挤进那个 2000 字符的列；</li>
 *   <li>只读回查<b>不改状态、不写审计</b>——与 outbox 端点同一条规矩；</li>
 *   <li>历史任务没有明细时如实说「没记录」，不能返回空列表冒充「没有拒绝」。</li>
 * </ol>
 *
 * <p><b>为什么不带 {@code @Transactional}</b>：协调器用 {@code REQUIRES_NEW} 写失败状态，
 * 外层事务回滚会把那次写入抹掉，断言就成了假绿。</p>
 */
@SpringBootTest
class ArtifactRejectionsRecordTest {

    private static final String MODEL = "test-model-deepseek-v4";

    /** 两个故事各自返回的留痕 id：明细里的 skillRunId 必须是<b>最后</b>那个，与任务行一致。 */
    private static final long RUN_ID_FIRST = 9_800_001L;
    private static final long RUN_ID_LAST = 9_800_002L;

    /** 两个故事都产出的同一个包内公共类——这就是被闸门判为「会互相覆盖」的那一条。 */
    private static final String DUP_PATH = "src/main/java/com/bank/gen/common/Result.java";

    @Autowired
    private PlatformGenCoordinator coordinator;
    @MockBean
    private AiGateway aiGateway;
    @SpyBean
    private GitLabSyncService gitLabSyncService;
    @Autowired
    private ArtifactRejectionService artifactRejectionService;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private GitCredentialService gitCredentialService;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private IdGenerator idGenerator;

    @BeforeEach
    void resetMockState() {
        gitLabApiClient.resetMock();
    }

    @Test
    void 闸门阻断_被拒明细落库且可只读回查() {
        User leader = leader();
        Repo repo = repo("rej-record", leader);
        Requirement req = requirement();
        story(req, "理财申购");
        story(req, "理财赎回");
        link(req.getId(), repo.getId());
        bindCredential(leader, repo);

        // 故事一先写了一个公共类；故事二不知道已有，又写了一遍，内容还不一样。
        // 合并后同一条路径出现两次 → 闸门判「会互相覆盖」。这正是真实那次的形态。
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(result(RUN_ID_FIRST, List.of(
                                file(DUP_PATH,
                                        "package com.bank.gen.common;\n\npublic class Result {\n}\n", "CREATE"),
                                file("src/main/java/com/bank/gen/PurchaseService.java",
                                        "package com.bank.gen;\n\npublic class PurchaseService {\n}\n", "CREATE"))),
                        result(RUN_ID_LAST, List.of(
                                file(DUP_PATH,
                                        "package com.bank.gen.common;\n\npublic class Result<T> {\n}\n", "CREATE"),
                                file("src/main/java/com/bank/gen/RedeemService.java",
                                        "package com.bank.gen;\n\npublic class RedeemService {\n}\n", "CREATE"))));

        ArtifactGateBlockedException ex = assertThrows(ArtifactGateBlockedException.class,
                () -> coordinator.run(req.getId(), List.of(repo.getId()), leader.getId(), "张开发"));

        CodeGenTask task = latestTask(req.getId());
        CodeGenArtifactsRejectedVO vo = artifactRejectionService.inspect(task.getId());

        assertTrue(vo.recorded(), "闸门阻断过，明细就必须是「已记录」的");
        assertEquals(4, vo.totalFiles(), "两个故事各 2 个文件，合计 4 个");
        assertEquals(RUN_ID_LAST, vo.skillRunId(), "留痕 id 取最后一个故事的，与任务行一致");
        assertEquals(task.getSkillRunId(), vo.skillRunId(), "回查出来的留痕 id 必须和任务行一样");

        assertEquals(ex.rejected().size(), vo.rejected().size(),
                "异常里几条，库里就该能查回几条——少一条就是又丢了一次线索");
        CodeGenArtifactsRejectedVO.RejectedFileVO first = vo.rejected().get(0);
        assertEquals(DUP_PATH, first.rawPath(), "rawPath 要原样返回，用户才认得出是哪个文件");
        assertTrue(first.reason().contains("重复"),
                "理由要说出为什么被拒，不能只给一句「不合格」。实际：" + first.reason());
        // 仓库零调用：被拒就一个文件都不许往分支上写
        verify(gitLabSyncService, never()).commitFiles(any(), anyString(), anyList(), anyString(),
                any(CommitIdentity.class), any(PushCredential.class));
    }

    /**
     * 明细<b>不进</b> {@code errorMessage}：那一列是 {@code VARCHAR(2000)}，一句话的摘要，
     * 用来在任务列表上让用户看懂「失败了、为什么」。把明细塞进去会让列表行被截断成乱码。
     */
    @Test
    void 明细不塞进errorMessage_那一列仍是一句话() {
        User leader = leader();
        Repo repo = repo("rej-msg", leader);
        Requirement req = requirement();
        story(req, "额度冻结");
        story(req, "额度释放");
        link(req.getId(), repo.getId());
        bindCredential(leader, repo);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(result(RUN_ID_FIRST, List.of(
                                file(DUP_PATH, "package com.bank.gen.common;\n\npublic class Result {\n}\n", "CREATE"),
                                file("src/main/java/com/bank/gen/FreezeService.java",
                                        "package com.bank.gen;\n\npublic class FreezeService {\n}\n", "CREATE"))),
                        result(RUN_ID_LAST, List.of(
                                file(DUP_PATH, "package com.bank.gen.common;\n\npublic class Result<T> {\n}\n", "CREATE"),
                                file("src/main/java/com/bank/gen/ReleaseService.java",
                                        "package com.bank.gen;\n\npublic class ReleaseService {\n}\n", "CREATE"))));

        ArtifactGateBlockedException ex = assertThrows(ArtifactGateBlockedException.class,
                () -> coordinator.run(req.getId(), List.of(repo.getId()), leader.getId(), "张开发"));

        CodeGenTask task = latestTask(req.getId());
        assertEquals(ex.getMessage(), task.getErrorMessage(),
                "errorMessage 保持那一句汇总，一个字都不许改");
        assertFalse(task.getErrorMessage().contains(DUP_PATH),
                "明细不许挤进 errorMessage。实际：" + task.getErrorMessage());
        assertTrue(task.getErrorMessage().length() <= 2000,
                "列只有 2000 字符，超了会写库失败。实际长度：" + task.getErrorMessage().length());
    }

    /**
     * 只读就是只读：查一次不许让任务看起来「有新动静」，也不许在审计里留下一条没人操作的记录。
     */
    @Test
    void 只读回查不改状态也不写审计() {
        User leader = leader();
        Repo repo = repo("rej-readonly", leader);
        Requirement req = requirement();
        story(req, "赎回确认");
        story(req, "赎回撤销");
        link(req.getId(), repo.getId());
        bindCredential(leader, repo);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(result(RUN_ID_FIRST, List.of(
                                file(DUP_PATH, "package com.bank.gen.common;\n\npublic class Result {\n}\n", "CREATE"),
                                file("src/main/java/com/bank/gen/ConfirmService.java",
                                        "package com.bank.gen;\n\npublic class ConfirmService {\n}\n", "CREATE"))),
                        result(RUN_ID_LAST, List.of(
                                file(DUP_PATH, "package com.bank.gen.common;\n\npublic class Result<T> {\n}\n", "CREATE"),
                                file("src/main/java/com/bank/gen/CancelService.java",
                                        "package com.bank.gen;\n\npublic class CancelService {\n}\n", "CREATE"))));

        assertThrows(ArtifactGateBlockedException.class,
                () -> coordinator.run(req.getId(), List.of(repo.getId()), leader.getId(), "张开发"));

        CodeGenTask before = latestTask(req.getId());
        CodeGenStatus statusBefore = before.getStatus();
        Instant updatedBefore = before.getUpdatedAt();
        String errorBefore = before.getErrorMessage();
        Long runIdBefore = before.getSkillRunId();
        long auditBefore = auditLogRepository.countByRequirementId(req.getId());

        artifactRejectionService.inspect(before.getId());
        artifactRejectionService.inspect(before.getId());

        CodeGenTask after = codeGenTaskRepository.findById(before.getId()).orElseThrow();
        assertEquals(statusBefore, after.getStatus(), "只读查询不许改状态");
        assertEquals(updatedBefore, after.getUpdatedAt(), "只读查询不许动 updatedAt");
        assertEquals(errorBefore, after.getErrorMessage(), "只读查询不许改错误摘要");
        assertEquals(runIdBefore, after.getSkillRunId(), "只读查询不许改留痕 id");
        assertEquals(auditBefore, auditLogRepository.countByRequirementId(req.getId()),
                "只读查询不许写审计——写一条就意味着「有人查过也算一次操作」");
    }

    /**
     * 历史任务（明细落库之前的）没有这一列的值。这时必须说「未记录」，
     * 返回一个空列表会让读的人以为「确认没有文件被拒」——那是把「不知道」说成了「没有」。
     */
    @Test
    void 历史任务没有明细_如实说未记录而不是空列表() {
        Requirement req = requirement();
        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(req.getId());
        task.setMode(CodeGenMode.PLATFORM);
        task.setRepoId(1L);
        task.setBranchName("feature/" + req.getCode());
        task.setStatus(CodeGenStatus.FAILED);
        task.setSkillRunId(3_210_000L);
        task.setErrorMessage("模型产出 100 个文件，其中 3 个无法安全提交（路径不可信或内容为空）。");
        task.setRetryRound(0);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        codeGenTaskRepository.save(task);

        CodeGenArtifactsRejectedVO vo = artifactRejectionService.inspect(task.getId());

        assertFalse(vo.recorded(), "这一列当初没写，现在只能如实说没记录");
        assertTrue(vo.rejected().isEmpty(), "没有明细时列表就是空的，但不能因此宣称「没有拒绝」");
        assertNull(vo.totalFiles(), "总文件数也没记录，不要编一个 0 出来");
        assertEquals(3_210_000L, vo.skillRunId(),
                "留痕 id 那一列当时就写了，要照实返回——用户据此还能读到模型原文");
    }

    @Test
    void 任务不存在_抛404() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> artifactRejectionService.inspect(404_404_404L));
        assertEquals(404, ex.getCode(), "查不存在的任务要明确说找不到，不能返回空对象");
    }

    // ==================== 脚手架 ====================

    private CodeGenTask latestTask(Long requirementId) {
        return codeGenTaskRepository.findByRequirementId(requirementId).stream()
                .max((a, b) -> a.getId().compareTo(b.getId()))
                .orElseThrow(() -> new AssertionError("失败也要留下任务行，否则用户在页面上看不到为什么失败"));
    }

    private AiResult<List<Map<String, Object>>> result(long runId, List<Map<String, Object>> files) {
        AiRunMeta meta = new AiRunMeta(runId, AiMode.REAL, MODEL, "code_generate", "3.2.0",
                120L, 1000, 2000, "stop", Instant.now(), null);
        return AiResult.of(files, meta);
    }

    private Map<String, Object> file(String path, String content, String changeType) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fileName", path);
        m.put("content", content);
        m.put("changeType", changeType);
        return m;
    }

    private User leader() {
        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("platform-leader@abc-bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("platform-leader-git");
        return userRepository.save(dev);
    }

    private Repo repo(String key, User owner) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, owner == null ? null : owner.getId()));
    }

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-REJ-" + r.getId());
        r.setTitle("被拒明细需求");
        r.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private UserStory story(Requirement req, String title) {
        UserStory s = new UserStory();
        s.setId(idGenerator.nextId());
        s.setCode("STORY-" + req.getId() + "-" + (userStoryRepository.findByRequirementId(req.getId()).size() + 1));
        s.setRequirementId(req.getId());
        s.setTitle(title);
        s.setDescription(title + "的描述");
        s.setStoryPoint(3);
        s.setStoryPointSource("AI_ESTIMATED");
        s.setPriority(3);
        s.setSource(SourceEnum.AI_GENERATED);
        s.setVersion(1);
        s.setActive(true);
        s.setCreatedAt(Instant.now());
        s.setUpdatedAt(Instant.now());
        return userStoryRepository.save(s);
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

    private void bindCredential(User user, Repo repo) {
        gitCredentialService.bind(user.getId(), repo.getId(), GitCredentialType.PAT,
                "glpat-abcdefghijklmnop", null, null);
    }
}
