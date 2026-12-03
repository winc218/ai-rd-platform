package com.bank.aird.service.codegen;

import com.bank.aird.ai.AiGateway;
import com.bank.aird.ai.AiMode;
import com.bank.aird.ai.AiResult;
import com.bank.aird.ai.AiRunMeta;
import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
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
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import com.bank.aird.support.PlatformPush;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;

import java.time.Instant;
import java.util.ArrayList;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ⑤ 的输入来自模型，不是模板拼装——这一条要能在<b>仓库层面</b>验证。
 *
 * <p>本测试盯四件事，每件都对应一个「如果错了，用户在页面上会被骗」的形态：</p>
 * <ol>
 *   <li>模型产出 3 个可信文件 → 3 个都进 {@code commitFiles} 的 blobs，一个都不许少；</li>
 *   <li>其中一个路径是 {@code unknown-0}（模型没给路径）→ <b>整批阻断</b>，仓库零调用。
 *       半截提交比失败更糟：用户看到「已推送」，仓库里却是编译不过的半套代码；</li>
 *   <li>模型调用本身失败 → 不提交，任务标 {@code FAILED}（不是静默跳过）；</li>
 *   <li>提交 message 的 {@code Model:} trailer 与 {@code AiResult.meta} 里的模型名一致——
 *       元数据说谎比没有元数据更坏。</li>
 * </ol>
 *
 * <p><b>为什么不带 {@code @Transactional}</b>：协调器用 {@code REQUIRES_NEW} 写失败留痕与 outbox，
 * 外层事务回滚会让那些行消失，断言就成了假绿。</p>
 */
// 路径A 声明：本类断言的是「平台建分支/提交/建 MR」，能力保留、默认已关（见 PlatformPush）。
@TestPropertySource(properties = PlatformPush.ENABLED)
@SpringBootTest
class PlatformGenRealInputTest {

    private static final String MODEL = "test-model-deepseek-v4";

    @Autowired
    private PlatformGenCoordinator coordinator;
    @MockBean
    private AiGateway aiGateway;
    @SpyBean
    private GitLabSyncService gitLabSyncService;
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
    void 模型产出3个可信文件_全部进CommitBlob() {
        User leader = leader();
        Repo repo = repo("real-input-3", leader);
        Requirement req = requirement();
        story(req, "转账指令校验");
        link(req.getId(), repo.getId());
        bindCredential(leader, repo);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(result(List.of(
                        file("src/main/java/com/bank/gen/TransferPayService.java",
                                "package com.bank.gen;\n\npublic class TransferPayService {\n}\n", "CREATE"),
                        file("src/main/java/com/bank/gen/TransferPayController.java",
                                "package com.bank.gen;\n\npublic class TransferPayController {\n}\n", "CREATE"),
                        file("src/main/java/com/bank/gen/TransferPayRepository.java",
                                "package com.bank.gen;\n\npublic class TransferPayRepository {\n}\n", "CREATE"))));

        coordinator.run(req.getId(), List.of(repo.getId()), leader.getId(), "张开发");

        List<CommitPublisher.FileBlob> sent = captureCommitBlobs();
        assertEquals(3, sent.size(), "模型产出 3 个文件，就必须提交 3 个，不能丢");
        assertTrue(sent.stream().anyMatch(b -> b.filePath().endsWith("TransferPayService.java")));
        assertTrue(sent.stream().anyMatch(b -> b.filePath().endsWith("TransferPayController.java")));
        assertTrue(sent.stream().anyMatch(b -> b.filePath().endsWith("TransferPayRepository.java")));
    }

    @Test
    void 模型产出含unknown0_阻断且仓库零调用() {
        User leader = leader();
        Repo repo = repo("real-input-block", leader);
        Requirement req = requirement();
        story(req, "开户流程");
        link(req.getId(), repo.getId());
        bindCredential(leader, repo);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(result(List.of(
                        file("src/main/java/com/bank/gen/AccountOpenService.java",
                                "package com.bank.gen;\n\npublic class AccountOpenService {\n}\n", "CREATE"),
                        file("unknown-0", "package com.bank.gen;\n\npublic class Orphan {\n}\n", "CREATE"),
                        file("src/main/java/com/bank/gen/AccountOpenController.java",
                                "package com.bank.gen;\n\npublic class AccountOpenController {\n}\n", "CREATE"))));

        ArtifactGateBlockedException ex = assertThrows(ArtifactGateBlockedException.class,
                () -> coordinator.run(req.getId(), List.of(repo.getId()), leader.getId(), "张开发"));

        assertEquals(3, ex.totalFiles(), "异常要说清模型一共产出了几个文件");
        assertEquals(1, ex.rejected().size(), "只有 unknown-0 这一条不可信");
        assertTrue(ex.rejected().get(0).reason().contains("unknown") || ex.rejected().get(0).rawPath().contains("unknown"),
                "拒绝原因或原始路径要能指认出是哪个文件");
        assertNotNull(ex.skillRunId(), "阻断异常必须带执行留痕 id，用户才能回查模型原文");
        // 仓库零调用：一个文件都不许往分支上写
        verify(gitLabSyncService, never()).commitFiles(any(), anyString(), anyList(), anyString(),
                any(CommitIdentity.class), any(PushCredential.class));
        assertTrue(codeGenTaskRepository.findByRequirementId(req.getId()).stream()
                        .noneMatch(t -> t.getStatus() == CodeGenStatus.PUSHED),
                "阻断后不许出现已推送");
    }

    @Test
    void 模型调用失败_不提交且任务标FAILED() {
        User leader = leader();
        Repo repo = repo("real-input-throw", leader);
        Requirement req = requirement();
        story(req, "对账差错处理");
        link(req.getId(), repo.getId());
        bindCredential(leader, repo);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenThrow(new BusinessException(502, "模型上游超时"));

        assertThrows(RuntimeException.class,
                () -> coordinator.run(req.getId(), List.of(repo.getId()), leader.getId(), "张开发"));

        verify(gitLabSyncService, never()).commitFiles(any(), anyString(), anyList(), anyString(),
                any(CommitIdentity.class), any(PushCredential.class));
        List<CodeGenTask> tasks = codeGenTaskRepository.findByRequirementId(req.getId());
        assertFalse(tasks.isEmpty(), "失败也要留下任务行，否则用户看不到为什么失败");
        CodeGenTask latest = tasks.stream().max((a, b) -> a.getId().compareTo(b.getId())).orElseThrow();
        assertEquals(CodeGenStatus.FAILED, latest.getStatus());
        assertNotNull(latest.getErrorMessage(), "失败任务要带原始错误摘要，否则页面只能说「原因未记录」");
        assertTrue(latest.getErrorMessage().contains("模型上游超时"));
    }

    @Test
    void commitMessage的模型名与AiResult_meta一致() {
        User leader = leader();
        Repo repo = repo("real-input-meta", leader);
        Requirement req = requirement();
        story(req, "风险评估");
        link(req.getId(), repo.getId());
        bindCredential(leader, repo);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(result(List.of(
                        file("src/main/java/com/bank/gen/RiskAssessService.java",
                                "package com.bank.gen;\n\npublic class RiskAssessService {\n}\n", "CREATE"))));

        coordinator.run(req.getId(), List.of(repo.getId()), leader.getId(), "张开发");

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(gitLabSyncService).commitFiles(any(), anyString(), anyList(), message.capture(),
                any(CommitIdentity.class), any(PushCredential.class));
        assertTrue(message.getValue().contains("Model: " + MODEL),
                "提交 message 里的模型名必须是真实模型名，不能是 template-local。实际：\n" + message.getValue());
        assertFalse(message.getValue().contains("template-local"), "template-local 是模板时代的残值，不许再出现");
    }

    /**
     * 成功路径也要带上留痕 id：前端要拿它去 {@code GET /api/v1/ai/executions/{id}} 读本次的
     * aiMode / modelName / token。
     *
     * <p><b>为什么这条必须有</b>：{@code skillRunId} 原来只在失败路径写（gate 阻断时），成功任务的页面
     * 只能猜「这次是真模型还是演示」。写成 null 时前端无法区分「演示模式」和「只是没留痕」，
     * 这条用例把「成功就必须有 id」钉死。</p>
     */
    @Test
    void 成功任务也带留痕id_可直接回查模型来源() {
        User leader = leader();
        Repo repo = repo("real-input-runid-ok", leader);
        Requirement req = requirement();
        story(req, "额度冻结释放");
        link(req.getId(), repo.getId());
        bindCredential(leader, repo);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(result(List.of(
                        file("src/main/java/com/bank/gen/LimitFreezeService.java",
                                "package com.bank.gen;\n\npublic class LimitFreezeService {\n}\n", "CREATE"))));

        List<CodeGenTask> tasks = coordinator.run(req.getId(), List.of(repo.getId()), leader.getId(), "张开发");

        assertFalse(tasks.isEmpty(), "成功也要留下任务行");
        CodeGenTask task = tasks.get(tasks.size() - 1);
        assertEquals(9_900_001L, task.getSkillRunId(),
                "成功任务必须把本次生成调用的留痕 id 写到任务上，前端据此读 aiMode/modelName");
        assertNull(task.getErrorMessage(), "成功任务不该有错误摘要");
    }

    /**
     * 留痕 id 只写一次：失败路径已经写过时，成功路径不许覆盖它。
     *
     * <p>与 {@code markTaskFailed} 里 {@code if (latest.getSkillRunId() == null ...)} 的写法对齐——
     * 先记下的那条才是「导致这次失败的原因」，后面再写一条会把线索换成别的东西。</p>
     */
    @Test
    void 成功路径不覆盖已存在的留痕id() {
        User leader = leader();
        Repo repo = repo("real-input-runid-keep", leader);
        Requirement req = requirement();
        story(req, "凭证状态同步");
        link(req.getId(), repo.getId());
        bindCredential(leader, repo);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(result(List.of(
                        file("src/main/java/com/bank/gen/CredentialSyncService.java",
                                "package com.bank.gen;\n\npublic class CredentialSyncService {\n}\n", "CREATE"))));

        // 先手工占一个「历史留痕 id」，模拟 gate 阻断那次已经写过的值
        CodeGenTask pre = new CodeGenTask();
        pre.setId(idGenerator.nextId());
        pre.setRequirementId(req.getId());
        pre.setMode(CodeGenMode.PLATFORM);
        pre.setRepoId(repo.getId());
        pre.setBranchName("feature/" + req.getCode());
        pre.setStatus(CodeGenStatus.MODE_SELECTED);
        pre.setSkillRunId(1_234_567L);
        pre.setRetryRound(0);
        pre.setCreatedAt(Instant.now());
        pre.setUpdatedAt(Instant.now());
        codeGenTaskRepository.save(pre);

        List<CodeGenTask> tasks = coordinator.run(req.getId(), List.of(repo.getId()), leader.getId(), "张开发");

        assertFalse(tasks.isEmpty());
        CodeGenTask task = tasks.get(tasks.size() - 1);
        assertEquals(9_900_001L, task.getSkillRunId(),
                "新任务行自己带留痕 id，不被历史行影响");
        assertEquals(1_234_567L,
                codeGenTaskRepository.findById(pre.getId()).orElseThrow().getSkillRunId(),
                "历史任务行上的留痕 id 不许被改成别人的");
    }

    // ==================== 脚手架 ====================

    private List<CommitPublisher.FileBlob> captureCommitBlobs() {
        ArgumentCaptor<List<CommitPublisher.FileBlob>> blobs = ArgumentCaptor.forClass(List.class);
        verify(gitLabSyncService).commitFiles(any(), anyString(), blobs.capture(), anyString(),
                any(CommitIdentity.class), any(PushCredential.class));
        return blobs.getValue();
    }

    private AiResult<List<Map<String, Object>>> result(List<Map<String, Object>> files) {
        AiRunMeta meta = new AiRunMeta(9_900_001L, AiMode.REAL, MODEL, "code_generate", "3.2.0",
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
        r.setCode("REQ-REAL-" + r.getId());
        r.setTitle("真实产物需求");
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
