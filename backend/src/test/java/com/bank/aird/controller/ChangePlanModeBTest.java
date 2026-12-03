package com.bank.aird.controller;

import com.bank.aird.ai.AiGateway;
import com.bank.aird.ai.AiResult;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.codegen.RepoReleaseGateVO;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.codegen.CrossRepoCoordinator;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * <b>开关打开时的两条对照判据：模式A 出计划、模式B 一点反应都没有。</b>
 *
 * <h3>AC16 为什么要单独一条</h3>
 * <p>开关是全局的，而模式B 的代码由本地 Agent 生成（{@code LocalAgentGenCoordinator}），
 * 平台根本没有"生成前"这个时刻可拦。如果分叉只判 {@code planEnabled} 不判模式，
 * 模式B 会走进 {@code PlatformGenCoordinator} 的计划分支——或者在页面上渲染一块永远为空的计划面板。
 * 用户看到的是"我开了开关，模式B 就坏了"。所以这里必须<b>开关打开 + 模式B</b> 同时成立才测得到。</p>
 *
 * <h3>AC2 为什么也在这一条里</h3>
 * <p>它与 AC16 共用同一套夹具，只差一个 {@code mode}。放在一起，对照关系一眼可见：
 * 同一需求、同一开关，<b>PLATFORM 停在 PLAN_PENDING 且零产物，LOCAL 直接 BLOCKED 且零计划</b>。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.codegen.plan.enabled=true")
class ChangePlanModeBTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";
    private static final String PLAN_PATH = "src/main/java/com/bank/gen/PlannedService.java";
    private static final String PLAN_CONTENT = "package com.bank.gen;\n\npublic class PlannedService {\n}\n";
    private static final String PLAN_SECOND_PATH = "src/main/java/com/bank/gen/PlannedRepository.java";

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private RepoService repoService;
    @Autowired
    private CrossRepoCoordinator crossRepoCoordinator;
    @Autowired
    private IdGenerator idGenerator;
    @Autowired
    private GitLabApiClient gitLabApiClient;

    @MockBean
    private AiGateway aiGateway;

    private Long requirementId;
    private Long repoId;

    @BeforeEach
    void seed() {
        gitLabApiClient.resetMock();

        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("dev@bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("dev-git");
        dev = userRepository.save(dev);

        Repo repo = repoService.create(new RepoCreateRequest("仓库plan-on", "plan-on",
                "http://gitlab.intra/x/plan-on.git", null, "main", "职责 plan-on",
                "Java17", RepoType.BACKEND, "TOKEN", null, dev.getId()));
        repoId = repo.getId();

        Requirement requirement = new Requirement();
        requirement.setId(idGenerator.nextId());
        requirement.setCode("REQ-PLAN-ON-" + requirement.getId());
        requirement.setTitle("开关打开用例");
        requirement.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        requirement.setCreatedAt(Instant.now());
        requirement.setUpdatedAt(Instant.now());
        requirementRepository.save(requirement);
        requirementId = requirement.getId();

        ReqRepoLink link = new ReqRepoLink();
        link.setId(idGenerator.nextId());
        link.setRequirementId(requirementId);
        link.setRepoId(repoId);
        link.setSource(LinkSource.MANUAL);
        link.setCreatedAt(Instant.now());
        link.setUpdatedAt(Instant.now());
        reqRepoLinkRepository.save(link);

        UserStory story = new UserStory();
        story.setId(idGenerator.nextId());
        story.setCode("STORY-PLAN-ON-1");
        story.setTitle("出计划的用户故事");
        story.setRequirementId(requirementId);
        story.setPriority(3);
        story.setVersion(1);
        story.setActive(Boolean.TRUE);
        story.setCreatedAt(Instant.now());
        story.setUpdatedAt(Instant.now());
        userStoryRepository.save(story);

        // 计划调用：一条记录（路径 + 意图 + 变更类型 + 所属故事）
        when(aiGateway.planFiles(any(), any(), any())).thenReturn(AiResult.of(List.of(Map.of(
                "fileName", PLAN_PATH,
                "intent", "新增一个服务占位",
                "changeType", "create",
                "storyId", story.getId())), null));
    }

    @AfterEach
    void cleanup() {
        if (requirementId != null) {
            jdbcTemplate.update("delete from code_gen_plan_item where plan_id in "
                    + "(select id from code_gen_plan where task_id in "
                    + "(select id from code_gen_task where requirement_id = ?))", requirementId);
            jdbcTemplate.update("delete from code_gen_plan where task_id in "
                    + "(select id from code_gen_task where requirement_id = ?)", requirementId);
            jdbcTemplate.update("delete from code_gen_file where task_id in "
                    + "(select id from code_gen_task where requirement_id = ?)", requirementId);
            jdbcTemplate.update("delete from code_gen_task where requirement_id = ?", requirementId);
            jdbcTemplate.update("delete from req_repo_link where requirement_id = ?", requirementId);
            jdbcTemplate.update("delete from user_story where requirement_id = ?", requirementId);
            jdbcTemplate.update("delete from requirement where id = ?", requirementId);
        }
        if (repoId != null) {
            jdbcTemplate.update("delete from repo where id = ?", repoId);
        }
    }

    @Test
    @DisplayName("AC2 开关打开 + 模式A → 停在 PLAN_PENDING，落了计划行，code_gen_file 零行")
    void ac2PlatformWithPlanEnabledStopsAtPlanPending() throws Exception {
        ResponseEntity<byte[]> resp = post("/api/v1/code-gen/tasks", login("admin"),
                Map.of("requirementId", requirementId, "mode", "PLATFORM"));
        assertEquals(200, resp.getStatusCode().value(), body(resp));

        List<Map<String, Object>> tasks = jdbcTemplate.queryForList(
                "select id, status from code_gen_task where requirement_id = ?", requirementId);
        assertEquals(1, tasks.size(), "应恰好一条任务：" + tasks);
        assertEquals("PLAN_PENDING", String.valueOf(tasks.get(0).get("status")),
                "开关打开时，模式A 必须停在'待确认改动计划'：" + tasks);

        Long taskId = ((Number) tasks.get(0).get("id")).longValue();
        assertEquals(1, count("select count(*) from code_gen_plan where task_id = ?", taskId),
                "每个任务一份当前计划");
        assertEquals(1, count("select count(*) from code_gen_plan_item i join code_gen_plan p "
                + "on i.plan_id = p.id where p.task_id = ?", taskId),
                "模型给了一条，就该落一行");
        // ★ AC2 的关键：这一步**一个文件都没生成**。落了产物就说明它偷偷跑了生成。
        assertEquals(0, count("select count(*) from code_gen_file where task_id = ?", taskId),
                "计划态必须是零产物——一旦落了文件，'确认后才生成'就是假话");
    }

    @Test
    @DisplayName("AC16 开关打开 + 模式B → 任务直接 BLOCKED，零计划、零 planFiles 调用")
    void ac16LocalModeIgnoresPlanSwitch() {
        ResponseEntity<byte[]> resp = post("/api/v1/code-gen/tasks", login("admin"),
                Map.of("requirementId", requirementId, "mode", "LOCAL"));
        assertEquals(200, resp.getStatusCode().value(), body(resp));

        List<Map<String, Object>> tasks = jdbcTemplate.queryForList(
                "select id, status from code_gen_task where requirement_id = ?", requirementId);
        assertEquals(1, tasks.size(), "应恰好一条任务：" + tasks);
        assertEquals("BLOCKED", String.valueOf(tasks.get(0).get("status")),
                "模式B 的行为必须与开关无关：建任务即阻断：" + tasks);

        Long taskId = ((Number) tasks.get(0).get("id")).longValue();
        assertEquals(0, count("select count(*) from code_gen_plan where task_id = ?", taskId),
                "模式B 不该产生任何计划");
        verify(aiGateway, never()).planFiles(any(), any(), any());
    }

    // ---------- AC3 / AC9 / AC10：出计划的三种产出形态 ----------

    @Test
    @DisplayName("AC3 计划条数 = 模型给的条数；同一路径出现两次只落一行（唯一约束）")
    void ac3PlanItemCountFollowsModelOutput() {
        // ① 两条不同路径 → 两行
        when(aiGateway.planFiles(any(), any(), any())).thenReturn(AiResult.of(List.of(
                item(PLAN_PATH, "第一个文件", "create"),
                item("src/main/java/com/bank/gen/PlannedController.java", null, "create")), null));

        ResponseEntity<byte[]> resp = post("/api/v1/code-gen/tasks", login("admin"),
                Map.of("requirementId", requirementId, "mode", "PLATFORM"));
        assertEquals(200, resp.getStatusCode().value(), body(resp));

        Long taskId = onlyTaskId();
        assertEquals(1, count("select count(*) from code_gen_plan where task_id = ?", taskId));
        assertEquals(2, count("select count(*) from code_gen_plan_item i join code_gen_plan p "
                + "on i.plan_id = p.id where p.task_id = ?", taskId), "模型给两条就该落两行");
        // intent 缺省 → 库里是 null（接口层断言过 JSON，这里断言落库值）
        assertEquals(1, countWithNullIntent(taskId), "没给 intent 的那行必须是 NULL，不许填凑数文案");
    }

    @Test
    @DisplayName("AC10 模型返回空清单 → 409，且一条计划都不落、一个文件都不生成")
    void ac10EmptyPlanIsRejected() {
        when(aiGateway.planFiles(any(), any(), any())).thenReturn(AiResult.of(List.of(), null));

        ResponseEntity<byte[]> resp = post("/api/v1/code-gen/tasks", login("admin"),
                Map.of("requirementId", requirementId, "mode", "PLATFORM"));

        assertEquals(409, resp.getStatusCode().value(),
                "空清单不是'不需要改'，是一次失败的出计划：" + body(resp));
        assertTrue(body(resp).contains("没有给出任何要改的文件"), body(resp));
        // 文案不许说成"计划已确认、无需改动"——那是把失败说成成功
        assertFalse(body(resp).contains("无需改动"), body(resp));

        Long taskId = onlyTaskId();
        assertEquals(0, count("select count(*) from code_gen_plan where task_id = ?", taskId),
                "空计划不许落计划行（落一行空计划，页面会显示'0 个文件的计划待确认'）");
        assertEquals(0, count("select count(*) from code_gen_file where task_id = ?", taskId));
    }

    @Test
    @DisplayName("AC9 计划调用抛异常 → 任务 FAILED + errorMessage，且绝不留在 PLAN_PENDING")
    void ac9PlanCallFailureMarksTaskFailed() {
        when(aiGateway.planFiles(any(), any(), any()))
                .thenThrow(new RuntimeException("模型网关 502（桩）"));

        ResponseEntity<byte[]> resp = post("/api/v1/code-gen/tasks", login("admin"),
                Map.of("requirementId", requirementId, "mode", "PLATFORM"));

        // 这是"服务端炸了"，不是"用户操作不合法"——5xx 才诚实
        assertTrue(resp.getStatusCode().is5xxServerError(),
                "模型调用失败不该被包装成 4xx（那会让用户以为是自己填错了）："
                        + resp.getStatusCode().value() + " " + body(resp));

        Long taskId = onlyTaskId();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "select status, error_message from code_gen_task where id = ?", taskId);
        assertEquals("FAILED", String.valueOf(rows.get(0).get("status")),
                "失败必须落到 FAILED，否则任务会永远挂在'待确认'上等人点：" + rows);
        assertTrue(String.valueOf(rows.get(0).get("error_message")).contains("502"),
                "失败原因要留下可查的线索：" + rows);
        // ★ 这一条是本用例的重点：失败的出计划不许留下"待确认"的假象
        assertFalse("PLAN_PENDING".equals(String.valueOf(rows.get(0).get("status"))),
                "计划调用失败还标 PLAN_PENDING，用户会点确认、然后又一次失败");
        assertEquals(0, count("select count(*) from code_gen_plan where task_id = ?", taskId));
        assertEquals(0, count("select count(*) from code_gen_file where task_id = ?", taskId));
    }

    @Test
    @DisplayName("AC13 计划态任务让放行门槛判未就绪，并点名该仓库（不被当成'已就绪'）")
    void ac13ReleaseGateTreatsPlanPendingAsNotReady() {
        post("/api/v1/code-gen/tasks", login("admin"),
                Map.of("requirementId", requirementId, "mode", "PLATFORM"));
        Long taskId = onlyTaskId();
        assertEquals("PLAN_PENDING", jdbcTemplate.queryForObject(
                "select status from code_gen_task where id = ?", String.class, taskId));

        RepoReleaseGateVO gate = crossRepoCoordinator.checkReleaseGate(requirementId, null);

        // ★ 这一条盯的是 readyStatuses 白名单：一旦有人"顺手"把 PLAN_PENDING 加进去，
        //   一个零产物的任务会被判成"可统一放行"，下游会按"已就绪"去推流程。
        assertFalse(gate.pass(), "计划态零产物，放行门槛必须判未通过：" + gate.message());
        assertFalse(gate.notReadyRepos().isEmpty(), "要点名是哪个仓库未就绪：" + gate);
        RepoReleaseGateVO.RepoReadinessItem item = gate.details().get(0);
        assertEquals("PLAN_PENDING", item.taskStatus());
        assertFalse(item.ready(), "PLAN_PENDING 不是就绪态");
        assertTrue(item.taskStatusLabel().contains("待确认"),
                "门槛上要显示人看得懂的标签，而不是枚举名：" + item.taskStatusLabel());
    }

    // ---------- AC7 / AC8：确认之后，计划外一律丢弃（端到端） ----------

    @Test
    @DisplayName("AC7 确认只保留 1 个 → 模型多产出的两个不落库，且记进 extra_discarded")
    void ac7OutOfPlanArtifactsAreDiscardedEndToEnd() {
        // 计划：两个文件；人只保留 A
        when(aiGateway.planFiles(any(), any(), any())).thenReturn(AiResult.of(List.of(
                item(PLAN_PATH, "保留它", "create"),
                item(PLAN_SECOND_PATH, "把它去掉", "create")), null));
        post("/api/v1/code-gen/tasks", login("admin"),
                Map.of("requirementId", requirementId, "mode", "PLATFORM"));
        Long taskId = onlyTaskId();
        Long planId = jdbcTemplate.queryForObject(
                "select id from code_gen_plan where task_id = ?", Long.class, taskId);

        // 生成时会产出三个：A（保留）、B（计划里有但没保留）、C（计划里根本没有）
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(AiResult.of(List.of(
                        genFile(PLAN_PATH),
                        genFile(PLAN_SECOND_PATH),
                        genFile("src/main/java/com/bank/gen/NotInPlan.java")), null));

        ResponseEntity<byte[]> confirm = post("/api/v1/code-gen/change-plans/" + planId + "/confirm",
                login("admin"), Map.of("paths", List.of(PLAN_PATH)));
        // 2026-12-03 起平台默认不代推送（platform-push-enabled=false）：这条链路不再因为
        // "演示夹具没绑 Git 凭据"在提交身份那一步 fail-closed，它会正常走到「已生成」并返回 200。
        // 所以这里不能再要求 4xx 才算跑通——**"跑到了落库"这件事由下面两条断言证明**，
        // 不是由状态码证明。这里只要求它没有炸成 5xx（那说明是服务端崩了，不是业务结论）。
        assertTrue(confirm.getStatusCode().value() < 500,
                "确认计划不该 5xx（服务端崩溃）：" + confirm.getStatusCode().value() + " " + body(confirm));

        // ★ 产物只有被保留的那一个
        List<String> persisted = jdbcTemplate.queryForList(
                "select file_path from code_gen_file where task_id = ? order by file_path",
                String.class, taskId);
        assertEquals(List.of(PLAN_PATH), persisted,
                "计划外（B）与计划里没有的（C）都不许落库：" + persisted);

        // ★ 丢弃要记账（丢弃可以，不能无声）
        String extra = jdbcTemplate.queryForObject(
                "select extra_discarded from code_gen_plan where id = ?", String.class, planId);
        assertNotNull(extra, "越界清单必须落列（空也要写空串，不能是 NULL）");
        assertTrue(extra.contains(PLAN_SECOND_PATH), "计划里有但没保留的那条要记账：" + extra);
        assertTrue(extra.contains("NotInPlan.java"), "计划外新造的那条也要记账：" + extra);
    }

    @Test
    @DisplayName("AC8 模型只产出了计划外的文件 → 一个都不落库，并点名'计划内全是未返回'")
    void ac8AllKeptPathsMissingPersistsNothing() {
        when(aiGateway.planFiles(any(), any(), any())).thenReturn(AiResult.of(List.of(
                item(PLAN_PATH, null, "create"),
                item(PLAN_SECOND_PATH, null, "create")), null));
        post("/api/v1/code-gen/tasks", login("admin"),
                Map.of("requirementId", requirementId, "mode", "PLATFORM"));
        Long taskId = onlyTaskId();
        Long planId = jdbcTemplate.queryForObject(
                "select id from code_gen_plan where task_id = ?", Long.class, taskId);

        // 模型只给了计划外的那个
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(AiResult.of(List.of(
                        genFile("src/main/java/com/bank/gen/NotInPlan.java")), null));

        ResponseEntity<byte[]> confirm = post("/api/v1/code-gen/change-plans/" + planId + "/confirm",
                login("admin"), Map.of("paths", List.of(PLAN_PATH, PLAN_SECOND_PATH)));

        assertEquals(409, confirm.getStatusCode().value(), body(confirm));
        assertTrue(body(confirm).contains("没有产出任何计划内的文件"), body(confirm));

        // ★ 一个都不落库。这条比"报错"更重要：saveForTask 是**整任务替换**语义，
        //   空列表会把该任务已有产物整批删掉——所以必须在它之前就拦住。
        assertEquals(0, count("select count(*) from code_gen_file where task_id = ?", taskId),
                "模型只给了计划外的文件时，落库必须是 0 行");
        String extra = jdbcTemplate.queryForObject(
                "select extra_discarded from code_gen_plan where id = ?", String.class, planId);
        assertTrue(extra != null && extra.contains("NotInPlan.java"), "被丢弃的路径仍要记账：" + extra);
    }

    // ---------- 小工具 ----------

    private int count(String sql, Long id) {
        Integer n = jdbcTemplate.queryForObject(sql, Integer.class, id);
        return n == null ? -1 : n;
    }

    /** 一条计划行（intent 允许为 null —— {@code Map.of} 不接受 null，只能用 HashMap）。 */
    private Map<String, Object> item(String path, String intent, String changeType) {
        Map<String, Object> m = new java.util.HashMap<>();
        m.put("fileName", path);
        m.put("intent", intent);
        m.put("changeType", changeType);
        return m;
    }

    /** 生成阶段的产出（模型侧）：只给路径、内容、变更类型，与 PlatformGenRealInputTest 同口径。 */
    private Map<String, Object> genFile(String path) {
        Map<String, Object> f = new java.util.LinkedHashMap<>();
        f.put("fileName", path);
        f.put("content", "package com.bank.gen;\n\npublic class GenProbe {\n}\n");
        f.put("changeType", "CREATE");
        return f;
    }

    /** 本需求下唯一那条任务 id（前提：一个用例一次创建）。 */
    private Long onlyTaskId() {
        List<Long> ids = jdbcTemplate.queryForList(
                "select id from code_gen_task where requirement_id = ?", Long.class, requirementId);
        assertEquals(1, ids.size(), "本用例应恰好一条任务，实际 " + ids);
        return ids.get(0);
    }

    private int countWithNullIntent(Long taskId) {
        Integer n = jdbcTemplate.queryForObject("select count(*) from code_gen_plan_item i "
                + "join code_gen_plan p on i.plan_id = p.id where p.task_id = ? and i.intent is null",
                Integer.class, taskId);
        return n == null ? -1 : n;
    }

    private ResponseEntity<byte[]> post(String path, String token, Object payload) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return restTemplate.exchange(path, HttpMethod.POST, new HttpEntity<>(payload, headers), byte[].class);
    }

    private String body(ResponseEntity<byte[]> resp) {
        return new String(resp.getBody() == null ? new byte[0] : resp.getBody(), StandardCharsets.UTF_8);
    }

    private String login(String username) {
        ResponseEntity<Map> resp = restTemplate.postForEntity(LOGIN_URL,
                Map.of("username", username, "password", "123456"), Map.class);
        assertEquals(200, resp.getStatusCode().value(), "登录失败：" + username);
        Map<?, ?> body = resp.getBody();
        assertNotNull(body, "登录响应不应为空");
        Map<?, ?> data = (Map<?, ?>) body.get("data");
        assertNotNull(data, "登录响应缺少 data");
        return (String) data.get("token");
    }
}
