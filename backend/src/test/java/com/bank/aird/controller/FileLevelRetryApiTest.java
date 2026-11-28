package com.bank.aird.controller;

import com.bank.aird.ai.AiGateway;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.entity.Requirement;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.codegen.GeneratedFileStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 两个端点的 <b>HTTP 层</b>判据：返回码三档（AC18）与"无权限不泄露"（AC13）。
 *
 * <p><b>为什么只能在 HTTP 层测</b>：</p>
 * <ul>
 *   <li>返回码是<b>响应</b>的属性，服务层返回的是对象，看不出 404 / 409 / 500 的区别；</li>
 *   <li>泄露发生在<b>序列化阶段</b>——服务层抛异常、控制器却已经把 {@code CodeGenFileVO} 拼进了错误体，
 *       这种情况服务层断言照样绿，而响应里已经有路径了。
 *       更隐蔽的一种：先查产物再验权限时，服务层断言依然绿，<b>但日志里已经记下他查了哪些文件</b>——
 *       那也是泄露。</li>
 * </ul>
 *
 * <p><b>为什么断言里绝不出现 {@code code==200 || code==404}</b>：那等于什么都没测——
 * 实现返 500、403 或者一个 HTML 错误页都能过。本类的每一条都写死一个数。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FileLevelRetryApiTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";
    /** 故意起一个"看一眼就知道是谁"的名字：泄露断言比的是这个子串。 */
    private static final String SECRET_PATH = "src/main/java/com/bank/gen/SecretProbeService.java";
    private static final String SECRET_CONTENT = "package com.bank.gen;\n\npublic class SecretProbeService {\n}\n";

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
    private IdGenerator idGenerator;

    /** 只为了"校验发生在读产物之前"这一条：服务层断言看不出来，只能看它有没有被调用。 */
    @SpyBean
    private GeneratedFileStore fileStore;
    @MockBean
    private AiGateway aiGateway;

    private Long requirementId;
    /** T1：任务存在、零产物（纯自动闭环的典型形态）。 */
    private Long emptyTaskId;
    /** 有产物的任务（验证同源派生 + 泄露面）。 */
    private Long taskWithFileId;

    @BeforeEach
    void seed() {
        Requirement requirement = new Requirement();
        requirement.setId(idGenerator.nextId());
        requirement.setCode("REQ-FILE-API-" + requirement.getId());
        requirement.setTitle("按文件重做 API 用例");
        requirement.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        requirement.setCreatedAt(Instant.now());
        requirement.setUpdatedAt(Instant.now());
        requirementRepository.save(requirement);
        requirementId = requirement.getId();

        // T1：状态是 GENERATED（看起来"生成成功"），但产物表一行都没有。
        //       这条夹具专治"按 status 猜可用性"——猜的话 patchBundleAvailable 会是 true。
        emptyTaskId = codeGenTaskRepository.save(task(CodeGenStatus.GENERATED)).getId();
        taskWithFileId = codeGenTaskRepository.save(task(CodeGenStatus.GENERATED)).getId();
        jdbcTemplate.update("insert into code_gen_file (id, task_id, file_path, content, sha256,"
                        + " change_hint, created_at) values (?,?,?,?,?,?,?)",
                idGenerator.nextId(), taskWithFileId, SECRET_PATH, SECRET_CONTENT,
                "0".repeat(64), "create", Instant.now());
    }

    @AfterEach
    void cleanup() {
        for (Long id : new Long[]{emptyTaskId, taskWithFileId}) {
            if (id != null) {
                jdbcTemplate.update("delete from code_gen_file where task_id = ?", id);
                jdbcTemplate.update("delete from code_gen_task where id = ?", id);
            }
        }
        if (requirementId != null) {
            jdbcTemplate.update("delete from requirement where id = ?", requirementId);
        }
    }

    // ---------- J20 / AC18 ----------

    @Test
    @DisplayName("J20-T1 任务存在、零产物 → 200 + 空数组（这是默认形态，不是错误）")
    void j20T1ExistingTaskWithoutArtifactsReturns200AndEmptyArray() throws Exception {
        ResponseEntity<byte[]> resp = get("/api/v1/code-gen/tasks/" + emptyTaskId + "/files", login("admin"));

        assertEquals(200, resp.getStatusCode().value(),
                "空表是默认形态（纯自动闭环只写 artifact_result）。返 404/500 就是把'这个需求没跑过平台生成'当成了 bug");
        JsonNode data = data(resp);
        assertTrue(data.isArray(), "data 必须是数组：" + body(resp));
        assertEquals(0, data.size(), "空数组，不是 null、不是对象：" + body(resp));
    }

    @Test
    @DisplayName("J20-T2 task id 不存在 → 404（不许吞成 200 + 空数组）")
    void j20T2MissingTaskReturns404() {
        long ghost = 9_999_999_999L;
        ResponseEntity<byte[]> resp = get("/api/v1/code-gen/tasks/" + ghost + "/files", login("admin"));

        assertEquals(404, resp.getStatusCode().value(),
                "'任务不存在'与'任务在但没产物'必须分开：前者是 bug，后者是正常态，两者引导完全不同。"
                        + "把 404 吞成 200+[] 比返 500 更难发现");
    }

    @Test
    @DisplayName("J20-T3 直接调重做端点（无产物）→ 409 且零模型调用（不是 404）")
    void j20T3RetryFilesWithoutArtifactsIs409AndNeverCallsModel() {
        ResponseEntity<byte[]> resp = post("/api/v1/code-gen/tasks/" + emptyTaskId + "/retry-files",
                login("admin"), Map.of("paths", List.of(SECRET_PATH)));

        assertEquals(409, resp.getStatusCode().value(),
                "操作不可执行 → 409。用 404 会让人以为任务没了；而且不许先跑模型再发现");
        String body = body(resp);
        assertTrue(body.contains("没有已落库的产物"), "文案要说清是'没跑过平台生成'：" + body);

        verify(aiGateway, never()).fileResults(any(), any(), any(), any(), anyInt(), anyBoolean());
        int rows = jdbcTemplate.queryForObject("select count(*) from code_gen_file where task_id = ?",
                Integer.class, emptyTaskId);
        assertEquals(0, rows);
    }

    @Test
    @DisplayName("J20-④ patchBundleAvailable 与产物清单同源：status=GENERATED 但零产物 → 必须 false")
    void j20PatchBundleAvailabilityComesFromTheSameCount() throws Exception {
        // ① 同源：两个入口对同一个任务必须给出一致结论
        JsonNode emptyDetail = data(get("/api/v1/code-gen/tasks/" + emptyTaskId, login("admin")));
        assertFalse(emptyDetail.path("patchBundleAvailable").asBoolean(),
                "状态是 GENERATED 但产物表空 → 不能说可以导出/可以重做。"
                        + "按 status 推的话这里会是 true，而点下去必然 409");

        JsonNode withFileDetail = data(get("/api/v1/code-gen/tasks/" + taskWithFileId, login("admin")));
        assertTrue(withFileDetail.path("patchBundleAvailable").asBoolean(),
                "有产物就必须是 true");

        // ② 只查一次计数：两处各自推导 = 两处口径，今天恰好一致、明天一定分叉
        clearInvocations(fileStore);
        get("/api/v1/code-gen/tasks/" + taskWithFileId, login("admin"));
        verify(fileStore, times(1)).countByTask(taskWithFileId);
    }

    // ---------- J21 / AC13 ----------

    @Test
    @DisplayName("J21 无 codegen:run 权限 → 两个端点都 403，响应体不含任何路径/计数，且读产物之前就被拦下")
    void j21WithoutPermissionNothingLeaks() {
        String token = login("qa");
        clearInvocations(fileStore);

        ResponseEntity<byte[]> read = get("/api/v1/code-gen/tasks/" + taskWithFileId + "/files", token);
        assertEquals(403, read.getStatusCode().value(), "QA 没有 codegen:run，读清单必须被拒");
        assertNoLeak(read, "GET /files");

        ResponseEntity<byte[]> retry = post("/api/v1/code-gen/tasks/" + taskWithFileId + "/retry-files",
                token, Map.of("paths", List.of(SECRET_PATH)));
        assertEquals(403, retry.getStatusCode().value(), "QA 没有 codegen:run，重做必须被拒");
        assertNoLeak(retry, "POST /retry-files");

        // 校验发生在读产物之前：先查后验权时 403 照样能返回，但日志里已经记下他查了哪些文件
        verify(fileStore, never()).listByTask(any());
    }

    // ==================== 脚手架 ====================

    private void assertNoLeak(ResponseEntity<byte[]> resp, String what) {
        String body = body(resp);
        assertFalse(body.contains(SECRET_PATH),
                what + " 的 403 响应体里出现了文件路径 —— 泄露发生在序列化阶段，服务层断言看不见它：" + body);
        assertFalse(body.contains("SecretProbe"),
                what + " 的 403 响应体里出现了类名：" + body);
        assertFalse(body.contains("\"updated\"") || body.contains("\"missing\""),
                what + " 的 403 响应体里出现了结果计数：" + body);
        assertFalse(body.contains("STORY-" + requirementId),
                what + " 的 403 响应体里出现了故事号：" + body);
    }

    private CodeGenTask task(CodeGenStatus status) {
        CodeGenTask t = new CodeGenTask();
        t.setId(idGenerator.nextId());
        t.setRequirementId(requirementId);
        t.setMode(CodeGenMode.PLATFORM);
        t.setStatus(status);
        t.setBranchName("feature/file-retry-api");
        t.setGitlabVerified(false);
        t.setRetryRound(0);
        t.setFileRetryRound(0);
        t.setCreatedAt(Instant.now());
        t.setUpdatedAt(Instant.now());
        return t;
    }

    private JsonNode data(ResponseEntity<byte[]> resp) throws Exception {
        assertEquals(200, resp.getStatusCode().value(), body(resp));
        return objectMapper.readTree(body(resp)).path("data");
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
