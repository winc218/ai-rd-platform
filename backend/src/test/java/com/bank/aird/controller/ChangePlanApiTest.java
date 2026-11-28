package com.bank.aird.controller;

import com.bank.aird.ai.AiGateway;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.CodeGenChangePlan;
import com.bank.aird.entity.CodeGenChangePlanItem;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.CodeGenChangePlanItemRepository;
import com.bank.aird.repository.CodeGenChangePlanRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.codegen.PlatformGenCoordinator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 改动计划（P0-1）的 <b>HTTP 层</b>判据：文案分档、空清单拒绝、确认幂等、放弃、权限。
 *
 * <h3>为什么这些只能在这一层测</h3>
 * <ul>
 *   <li><b>文案分档</b>（AC12）是<b>响应体</b>的属性：服务层抛的是 {@code BusinessException}，
 *       断言它没抛/抛了都看不出"给用户看的那句话对不对"；</li>
 *   <li><b>幂等</b>（AC5）是"两次请求 → 一次生成"，必须看到<b>两次 HTTP 往返</b>各自的返回，
 *       中间那次条件 UPDATE 抢没抢到，只有从外面看才分得清；</li>
 *   <li><b>权限</b>（AC15）发生在过滤器链上，服务层根本不执行。</li>
 * </ul>
 *
 * <h3>为什么把 {@code PlatformGenCoordinator} 换成 mock</h3>
 * <p>确认之后那一段（生成 → 身份 → 推送）不是本类的被测对象，而且它依赖 GitLab 与凭据。
 * 用 mock 之后，"确认被调用了几次"变成可直接断言的事实——
 * 这恰恰是幂等那条判据要看的：<b>第二次确认不许再调一次生成</b>。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChangePlanApiTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";
    private static final String P1 = "src/main/java/com/bank/gen/PlanA.java";
    private static final String P2 = "src/main/java/com/bank/gen/PlanB.java";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private CodeGenChangePlanRepository planRepository;
    @Autowired
    private CodeGenChangePlanItemRepository itemRepository;
    @Autowired
    private IdGenerator idGenerator;

    /** 确认之后的生成链路由它负责；本类只关心"被调了几次"。 */
    @MockBean
    private PlatformGenCoordinator coordinator;
    /** 任何模型调用都不该在这些路径上发生。 */
    @MockBean
    private AiGateway aiGateway;

    private Long requirementId;
    private Long pendingTaskId;
    private Long pendingPlanId;
    private Long abandonTaskId;
    private Long abandonPlanId;

    @BeforeEach
    void seed() {
        Requirement requirement = new Requirement();
        requirement.setId(idGenerator.nextId());
        requirement.setCode("REQ-CHANGE-PLAN-" + requirement.getId());
        requirement.setTitle("改动计划 API 用例");
        requirement.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        requirement.setCreatedAt(Instant.now());
        requirement.setUpdatedAt(Instant.now());
        requirementRepository.save(requirement);
        requirementId = requirement.getId();

        CodeGenTask pending = codeGenTaskRepository.save(task(CodeGenStatus.PLAN_PENDING));
        pendingTaskId = pending.getId();
        pendingPlanId = plan(pendingTaskId, CodeGenChangePlan.PENDING).getId();

        CodeGenTask abandon = codeGenTaskRepository.save(task(CodeGenStatus.PLAN_PENDING));
        abandonTaskId = abandon.getId();
        abandonPlanId = plan(abandonTaskId, CodeGenChangePlan.PENDING).getId();

        // 确认成功时：mock 的 coordinator 返回一个"生成完"的任务
        when(coordinator.continueWithConfirmedPlan(anyLong(), anyList(), anyLong(), anyString()))
                .thenReturn(pending);
    }

    @AfterEach
    void cleanup() {
        for (Long planId : new Long[]{pendingPlanId, abandonPlanId}) {
            if (planId != null) {
                jdbcTemplate.update("delete from code_gen_plan_item where plan_id = ?", planId);
                jdbcTemplate.update("delete from code_gen_plan where id = ?", planId);
            }
        }
        for (Long taskId : new Long[]{pendingTaskId, abandonTaskId}) {
            if (taskId != null) {
                jdbcTemplate.update("delete from code_gen_task where id = ?", taskId);
            }
        }
        if (requirementId != null) {
            jdbcTemplate.update("delete from requirement where id = ?", requirementId);
        }
    }

    // ---------- AC12：计划态下"按文件重做"的文案档位 ----------

    @Test
    @DisplayName("AC12 计划态调 retry-files → 409，文案是'还没有可重做的'那一档，且不许出现'已推送'")
    void ac12RetryFilesOnPlanPendingUsesPreGenerationCopy() {
        ResponseEntity<byte[]> resp = post("/api/v1/code-gen/tasks/" + pendingTaskId + "/retry-files",
                login("admin"), Map.of("paths", List.of(P1)));

        assertEquals(409, resp.getStatusCode().value(), body(resp));
        String body = body(resp);
        assertTrue(body.contains("还没有可重做的产物"),
                "计划态是零产物，文案必须落在'还没有可重做的'这一档：" + body);
        assertTrue(body.contains("改动计划"),
                "要指向用户真正的下一步（去确认计划），而不是让他等：" + body);
        // ↓ 这三条是这条判据的重点：状态白名单一旦把 PLAN_PENDING 漏掉，
        //   用户会收到"已推送…两条出路是新建任务重生成"——而任务连生成都还没开始。
        assertFalse(body.contains("已推送"),
                "计划态不可能'已推送'，出现这四个字就是走错了分支：" + body);
        assertFalse(body.contains("新建一个代码生成任务重新生成"),
                "计划态的正确出路是'确认计划'，不是'重新生成'：" + body);
        assertFalse(body.contains("两条出路"),
                "那是已推送分支的话术：" + body);

        verify(aiGateway, never()).fileResults(any(), any(), any(), any(), anyInt(), anyBoolean());
    }

    // ---------- AC6：空清单不是"全部保留" ----------

    @Test
    @DisplayName("AC6 确认时 paths 为空 → 400，且计划仍是待确认、一次生成都没发起")
    void ac6EmptyKeepPathsIsRejected() {
        ResponseEntity<byte[]> resp = post("/api/v1/code-gen/change-plans/" + pendingPlanId + "/confirm",
                login("admin"), Map.of("paths", List.of()));

        assertEquals(400, resp.getStatusCode().value(),
                "空清单的语义是'一个都不留'，不是'全部保留'；必须响亮地失败：" + body(resp));
        String body = body(resp);
        assertTrue(body.contains("没有保留任何文件"), body);
        assertTrue(body.contains("放弃"), "要指路到'放弃这次计划'：" + body);

        assertEquals(CodeGenChangePlan.PENDING, planRepository.findById(pendingPlanId).orElseThrow().getStatus(),
                "被拒的确认不许改计划状态");
        verify(coordinator, never()).continueWithConfirmedPlan(anyLong(), anyList(), anyLong(), anyString());
    }

    // ---------- AC5：确认幂等 ----------

    @Test
    @DisplayName("AC5 连续确认两次 → 生成只发起一次（第二次直接返回当前状态）")
    void ac5ConfirmTwiceGeneratesOnce() {
        String token = login("admin");
        String url = "/api/v1/code-gen/change-plans/" + pendingPlanId + "/confirm";
        Map<String, Object> body = Map.of("paths", List.of(P1, P2));

        ResponseEntity<byte[]> first = post(url, token, body);
        assertEquals(200, first.getStatusCode().value(), body(first));

        ResponseEntity<byte[]> second = post(url, token, body);
        assertEquals(200, second.getStatusCode().value(),
                "重复确认不是错误，返回当前状态即可：" + body(second));

        // 这条是本用例的全部意义：条件 UPDATE 抢不到就不许再生成。
        verify(coordinator, times(1))
                .continueWithConfirmedPlan(anyLong(), anyList(), anyLong(), anyString());
        assertEquals(CodeGenChangePlan.CONFIRMED,
                planRepository.findById(pendingPlanId).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("AC4 确认落库：keep_paths_json 是确认那一刻的清单，kept 与之一致")
    void ac4KeepPathsSnapshotIsPersisted() {
        ResponseEntity<byte[]> resp = post("/api/v1/code-gen/change-plans/" + pendingPlanId + "/confirm",
                login("admin"), Map.of("paths", List.of(P1)));
        assertEquals(200, resp.getStatusCode().value(), body(resp));

        CodeGenChangePlan plan = planRepository.findById(pendingPlanId).orElseThrow();
        assertEquals(CodeGenChangePlan.CONFIRMED, plan.getStatus());
        assertNotNull(plan.getKeepPathsJson(), "必须落下确认那一刻的快照");
        assertTrue(plan.getKeepPathsJson().contains(P1), plan.getKeepPathsJson());
        assertFalse(plan.getKeepPathsJson().contains(P2), "没保留的路径不许进快照：" + plan.getKeepPathsJson());
        assertNotNull(plan.getConfirmedAt());
        assertNotNull(plan.getConfirmedBy());

        // 生成读的是快照，但界面回显读的是 kept —— 两者必须一致，否则"我取消了它，却还是被改了"
        List<CodeGenChangePlanItem> items = itemRepository.findByPlanIdOrderByFilePathAsc(pendingPlanId);
        assertEquals(2, items.size());
        assertEquals(P1, items.get(0).getFilePath());
        assertTrue(items.get(0).getKept(), "P1 保留了");
        assertFalse(items.get(1).getKept(), "P2 没保留");
    }

    @Test
    @DisplayName("AC4b 确认里带不在计划中的路径 → 400 并点名（不静默忽略）")
    void ac4bUnknownKeepPathIsRejected() {
        ResponseEntity<byte[]> resp = post("/api/v1/code-gen/change-plans/" + pendingPlanId + "/confirm",
                login("admin"), Map.of("paths", List.of("src/main/java/com/bank/gen/Ghost.java")));

        assertEquals(400, resp.getStatusCode().value(), body(resp));
        assertTrue(body(resp).contains("Ghost.java"), "要点名那条路径：" + body(resp));
        verify(coordinator, never()).continueWithConfirmedPlan(anyLong(), anyList(), anyLong(), anyString());
    }

    // ---------- AC11：放弃 ----------

    @Test
    @DisplayName("AC11 放弃 → 计划 ABANDONED、任务 TERMINATED、零生成")
    void ac11AbandonTerminatesTask() {
        ResponseEntity<byte[]> resp = post("/api/v1/code-gen/change-plans/" + abandonPlanId + "/abandon",
                login("admin"), Map.of());
        assertEquals(200, resp.getStatusCode().value(), body(resp));

        assertEquals(CodeGenChangePlan.ABANDONED,
                planRepository.findById(abandonPlanId).orElseThrow().getStatus());
        assertEquals(CodeGenStatus.TERMINATED,
                codeGenTaskRepository.findById(abandonTaskId).orElseThrow().getStatus(),
                "放弃要把任务收成 TERMINATED，否则它会永远挂在'待确认'上");
        verify(coordinator, never()).continueWithConfirmedPlan(anyLong(), anyList(), anyLong(), anyString());
        verify(aiGateway, never()).planFiles(any(), any(), any());
    }

    // ---------- 读取 ----------

    @Test
    @DisplayName("GET 计划：无计划的任务返回 data=null（不是 404、不是空对象）")
    void getPlanWithoutPlanReturnsNullData() throws Exception {
        CodeGenTask noPlan = codeGenTaskRepository.save(task(CodeGenStatus.GENERATED));
        try {
            ResponseEntity<byte[]> resp = get("/api/v1/code-gen/tasks/" + noPlan.getId() + "/change-plan",
                    login("admin"));
            assertEquals(200, resp.getStatusCode().value(), body(resp));
            assertTrue(objectMapper.readTree(body(resp)).path("data").isNull(),
                    "没有计划是正常形态（开关关闭/模式B/还没出计划），必须 data=null：" + body(resp));
        } finally {
            jdbcTemplate.update("delete from code_gen_task where id = ?", noPlan.getId());
        }
    }

    @Test
    @DisplayName("GET 计划：intent 缺省时 JSON 是 null（不许用路径反推一句填上）")
    void getPlanKeepsNullIntent() throws Exception {
        ResponseEntity<byte[]> resp = get("/api/v1/code-gen/tasks/" + pendingTaskId + "/change-plan",
                login("admin"));
        assertEquals(200, resp.getStatusCode().value(), body(resp));
        JsonNode data = objectMapper.readTree(body(resp)).path("data");
        assertEquals(2, data.path("items").size());
        assertTrue(data.path("items").get(0).path("intent").isNull(),
                "夹具没给 intent，接口就必须给 null：" + body(resp));
        assertTrue(data.path("items").get(0).path("kept").asBoolean(),
                "未确认时 kept 默认 true");
    }

    // ---------- AC15：权限 ----------

    @Test
    @DisplayName("AC15 无 token 调三个改动计划端点 → 401/403（不泄露计划内容）")
    void ac15EndpointsRequireAuth() {
        for (String path : List.of(
                "/api/v1/code-gen/tasks/" + pendingTaskId + "/change-plan",
                "/api/v1/code-gen/change-plans/" + pendingPlanId)) {
            ResponseEntity<byte[]> resp = restTemplate.getForEntity(path, byte[].class);
            assertTrue(resp.getStatusCode().value() == 401 || resp.getStatusCode().value() == 403,
                    path + " 未认证必须被拒，实际 " + resp.getStatusCode().value());
            assertFalse(body(resp).contains(P1), "拒绝响应里不许出现计划路径：" + body(resp));
        }
    }

    // ---------- 夹具 ----------

    private CodeGenTask task(CodeGenStatus status) {
        CodeGenTask t = new CodeGenTask();
        t.setId(idGenerator.nextId());
        t.setRequirementId(requirementId);
        t.setMode(CodeGenMode.PLATFORM);
        t.setStatus(status);
        t.setBranchName("feature/change-plan-api");
        t.setGitlabVerified(false);
        t.setRetryRound(0);
        t.setFileRetryRound(0);
        t.setCreatedAt(Instant.now());
        t.setUpdatedAt(Instant.now());
        return t;
    }

    private CodeGenChangePlan plan(Long taskId, String status) {
        CodeGenChangePlan plan = new CodeGenChangePlan();
        plan.setId(idGenerator.nextId());
        plan.setTaskId(taskId);
        plan.setStatus(status);
        plan.setCreatedAt(Instant.now());
        plan.setUpdatedAt(Instant.now());
        plan = planRepository.save(plan);

        // 两行：intent 故意留 null（AC3b：不许反推）
        itemRepository.save(item(plan.getId(), P1, null));
        itemRepository.save(item(plan.getId(), P2, null));
        return plan;
    }

    private CodeGenChangePlanItem item(Long planId, String path, String intent) {
        CodeGenChangePlanItem item = new CodeGenChangePlanItem();
        item.setId(idGenerator.nextId());
        item.setPlanId(planId);
        item.setFilePath(path);
        item.setIntent(intent);
        item.setStoryId(null);
        item.setChangeType("create");
        item.setKept(Boolean.TRUE);
        return item;
    }

    private ResponseEntity<byte[]> get(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return restTemplate.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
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
