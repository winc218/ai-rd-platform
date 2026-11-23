package com.bank.aird.service.codegen;

import com.bank.aird.ai.AiGateway;
import com.bank.aird.ai.AiMode;
import com.bank.aird.ai.AiResult;
import com.bank.aird.ai.AiRunMeta;
import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.SourceEnum;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.identity.GitCredentialService;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;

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
import static org.mockito.Mockito.when;

/**
 * 「谁发起了这次代码生成」必须事后能查到——不靠人认领。
 *
 * <p><b>为什么这条要单独钉死</b>：2026-11-14 有两次真实模型调用（15:18:08、15:32:09）把需求推到 ⑤，
 * 烧掉 484,097 token、仓库一行代码没进，事后要查「是谁发起的」，平台<b>四条路全都不通</b>：
 * 创建任务这一步没有任何审计（{@code CodeGenController.create()} 一行都不写）；任务行上
 * {@code registeredBy} 只有模式B 的「登记分支」会写，模式A 恒为 null；审计里最早的痕迹是生成<b>之后</b>的
 * {@code CODEGEN_PATH_BLOCKED}；HTTP 访问日志根本没开。最后只能靠当事人自己认领。</p>
 *
 * <p><b>为什么写在 {@link PlatformGenCoordinator#run} 而不是控制器</b>：控制器不是唯一入口——
 * {@code CrossRepoCoordinator.submitCrossRepo} 在跨仓库统一提交时直接调 {@code run()}，绕过控制器。
 * 只补在控制器里，那条路照样查不到人；而 {@code run()} 是所有平台侧入口的必经点。
 * 同理它必须写在<b>生成之前</b>：生成失败的场景恰恰是最需要知道「谁发起的」的场景，
 * 写在后头就只能记下成功的那一半。</p>
 *
 * <p><b>为什么不带 {@code @Transactional}</b>：协调器用 {@code REQUIRES_NEW} 写失败留痕，
 * 外层事务回滚会把断言依赖的行抹掉，结论就成了假绿。</p>
 */
@SpringBootTest
class CodeGenInitiationAuditTest {

    private static final String MODEL = "test-model-deepseek-v4";
    private static final long RUN_ID = 9_700_001L;
    private static final String CREATED = "CODEGEN_TASK_CREATED";

    @Autowired
    private PlatformGenCoordinator coordinator;
    @Autowired
    private LocalAgentGenCoordinator localCoordinator;
    @MockBean
    private AiGateway aiGateway;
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

    /**
     * 发起即留痕：一条审计说清「谁、什么时候、为哪个需求、哪些仓库、哪个模式」。
     *
     * <p>这四个字段少一个，事后都补不回来——actor 缺失只能靠人认领，repoIds 缺失就不知道钱花在哪，
     * mode 缺失就分不清是真跑还是登记。</p>
     */
    @Test
    void 发起代码生成就留痕_谁为哪些仓库发起的都能查() {
        User leader = leader();
        Repo repo = repo("init-audit-ok", leader);
        Requirement req = requirement();
        story(req, "转账预约");
        link(req.getId(), repo.getId());
        bindCredential(leader, repo);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(result(List.of(file("src/main/java/com/bank/gen/TransferPlanService.java",
                        "package com.bank.gen;\n\npublic class TransferPlanService {\n}\n"))));

        coordinator.run(req.getId(), List.of(repo.getId()), leader.getId(), "张开发");

        AuditLog row = initiation(req.getId());
        assertNotNull(row, "发起代码生成必须留一条 CODEGEN_TASK_CREATED，否则事后查不到是谁在跑");
        assertEquals(req.getId(), row.getRequirementId(), "留痕必须挂在需求上，否则审计页按需求筛不出来");
        assertEquals(leader.getId(), row.getActorId(), "actorId 要落到发起人，不能是系统或空");
        assertEquals("张开发", row.getActorName(), "actorName 要能直接给人看");

        Map<String, Object> detail = detailOf(row);
        assertEquals("PLATFORM", detail.get("mode"), "模式要记原值，否则分不清是真跑还是登记");
        assertEquals(List.of(repo.getId()), repoIdsOf(detail), "仓库要记解析后的真实目标，不是请求里的原样");
        assertEquals(Boolean.TRUE, detail.get("repoIdsFromRequest"),
                "要区分「用户显式指定仓库」与「由需求关联推出来」，否则看审计的人会以为是用户选的");
    }

    /**
     * <b>生成失败也要有这条留痕</b>——这是整条用例里最要紧的一条。
     *
     * <p>真实那两次调用最后都是 {@code FAILED}。如果留痕写在生成成功之后，那两次就一条都不会有，
     * 今天的结论依然是「不知道谁发起的」。留痕的价值在失败时最大，不在成功时。</p>
     */
    @Test
    void 生成中途失败也留痕_失败时正是最需要知道谁发起的() {
        User leader = leader();
        Repo repo = repo("init-audit-fail", leader);
        Requirement req = requirement();
        story(req, "对账差错");
        link(req.getId(), repo.getId());
        bindCredential(leader, repo);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenThrow(new BusinessException(502, "模型上游超时"));

        assertThrows(RuntimeException.class,
                () -> coordinator.run(req.getId(), List.of(repo.getId()), leader.getId(), "张开发"));

        AuditLog row = initiation(req.getId());
        assertNotNull(row, "生成失败时也必须能查到是谁发起的——留痕写在生成之后就等于只记成功的一半");
        assertEquals("张开发", row.getActorName());
        assertEquals(List.of(repo.getId()), repoIdsOf(detailOf(row)),
                "失败时同样要记下打到了哪个仓库，否则查账只知道有人跑了却不知道跑在哪");
    }

    /**
     * 一次发起一条，不随仓库数膨胀：审计是「谁发起了这次行动」，不是「每个仓库一条」。
     *
     * <p>写在按仓库循环里会变成 N 条，看审计页的人会以为用户发起了 N 次。</p>
     */
    @Test
    void 一次发起只留一条_不随仓库数量重复() {
        User leader = leader();
        Repo first = repo("init-audit-multi-a", leader);
        Repo second = repo("init-audit-multi-b", leader);
        Requirement req = requirement();
        story(req, "跨仓库分摊");
        link(req.getId(), first.getId());
        link(req.getId(), second.getId());
        bindCredential(leader, first);
        bindCredential(leader, second);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(result(List.of(file("src/main/java/com/bank/gen/AllocateService.java",
                        "package com.bank.gen;\n\npublic class AllocateService {\n}\n"))));

        coordinator.run(req.getId(), null, leader.getId(), "张开发");

        List<AuditLog> rows = auditLogRepository.findAll().stream()
                .filter(a -> req.getId().equals(a.getRequirementId()))
                .filter(a -> CREATED.equals(a.getAction()))
                .toList();
        assertEquals(1, rows.size(),
                "两个仓库也只该有一条发起留痕，否则审计页会把一次操作显示成两次。实际条数：" + rows.size());
        assertEquals(2, repoIdsOf(detailOf(rows.get(0))).size(),
                "两个仓库都要记在同一个 detail 里，一个都不能漏");
    }

    /**
     * 平台侧任务行上要能直接读到发起人。
     *
     * <p>{@code registeredBy} 原先只有模式B 的「登记分支」写，模式A 恒为 null，任务列表里那一列永远是「-」。
     * 这里把它补成「发起人」：两种模式填的都是「发起/登记这次生成的人」。</p>
     *
     * <p>{@code registeredAt} 保持为空——模式A 没有「登记分支」这个动作，给它填一个时间等于
     * 编造一件没发生过的事；发起时间看 {@code createdAt} 与上面那条审计行。</p>
     */
    @Test
    void 平台任务的发起人写在任务行上_登记时间不编造() {
        User leader = leader();
        Repo repo = repo("init-audit-regby", leader);
        Requirement req = requirement();
        story(req, "贷款展期");
        link(req.getId(), repo.getId());
        bindCredential(leader, repo);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(result(List.of(file("src/main/java/com/bank/gen/LoanRenewService.java",
                        "package com.bank.gen;\n\npublic class LoanRenewService {\n}\n"))));

        List<CodeGenTask> tasks = coordinator.run(req.getId(), List.of(repo.getId()),
                leader.getId(), "张开发");

        assertFalse(tasks.isEmpty(), "成功要有任务行");
        CodeGenTask task = tasks.get(tasks.size() - 1);
        assertEquals("张开发", task.getRegisteredBy(),
                "平台侧任务也要记下发起人，否则任务列表那一列永远是「-」");
        assertNull(task.getRegisteredAt(),
                "模式A 没有「登记分支」这个动作，不许给它编一个登记时间；发起时间看 createdAt");
    }

    /**
     * 模式B 不重复记：它创建任务时本来就有 {@code CODEGEN_LOCAL_BLOCKED}（带 actor），
     * 再加一条同名动作只会让审计页同一件事出现两行。
     *
     * <p>这条用例把「只补缺失的那一半」这个范围钉住，避免以后有人顺手把它加到模式B 里。</p>
     */
    @Test
    void 模式B不重复记_它本来就有自己的阻断留痕() {
        User leader = leader();
        Repo repo = repo("init-audit-local", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        localCoordinator.start(req.getId(), List.of(repo.getId()), leader.getId(), "张开发");

        assertNull(initiation(req.getId()),
                "模式B 创建任务时已有 CODEGEN_LOCAL_BLOCKED，不该再多一条 CODEGEN_TASK_CREATED");
        assertTrue(auditLogRepository.existsByRequirementIdAndAction(req.getId(), "CODEGEN_LOCAL_BLOCKED"),
                "模式B 自己那条留痕要在，否则就是两边都没有");
    }

    // ==================== 脚手架 ====================

    private AuditLog initiation(Long requirementId) {
        return auditLogRepository
                .findTopByRequirementIdAndActionOrderByCreatedAtDescIdDesc(requirementId, CREATED)
                .orElse(null);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> detailOf(AuditLog row) {
        assertNotNull(row.getDetailJson(), "留痕必须带 detail，只记一个动作名等于什么都没说");
        Map<String, Object> parsed = JsonUtil.fromJson(row.getDetailJson(), Map.class);
        assertNotNull(parsed, "detail 必须是可解析的 JSON。实际：" + row.getDetailJson());
        return parsed;
    }

    private List<Long> repoIdsOf(Map<String, Object> detail) {
        Object raw = detail.get("repoIds");
        assertNotNull(raw, "detail 里必须有 repoIds。实际：" + detail);
        return ((List<?>) raw).stream().map(v -> ((Number) v).longValue()).toList();
    }

    private AiResult<List<Map<String, Object>>> result(List<Map<String, Object>> files) {
        AiRunMeta meta = new AiRunMeta(RUN_ID, AiMode.REAL, MODEL, "code_generate", "3.2.0",
                120L, 1000, 2000, "stop", Instant.now(), null);
        return AiResult.of(files, meta);
    }

    private Map<String, Object> file(String path, String content) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fileName", path);
        m.put("content", content);
        m.put("changeType", "CREATE");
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
        r.setCode("REQ-INIT-" + r.getId());
        r.setTitle("发起留痕需求");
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
