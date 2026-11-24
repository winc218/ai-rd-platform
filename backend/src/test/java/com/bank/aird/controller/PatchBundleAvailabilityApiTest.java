package com.bank.aird.controller;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code GET /code-gen/tasks/{id}} 必须真的返回 {@code patchBundleAvailable}。
 *
 * <p><b>这条测的是「会不会被调用」，不是「函数算得对不对」</b>：上一轮的洞正是这个形态——
 * {@code patchBundleAvailable} 算得出来、界面判断也写对了，但任务详情根本没把它塞进响应，
 * 于是前端拿到的永远是 undefined，下载入口在模式A 的身份阻断态里永远不出现。
 * 服务层用例（{@code PatchBundleService.hasArtifacts}）证明不了这一点，只有走真实 HTTP 才行。</p>
 *
 * <p><b>为什么种 BLOCKED（模式A 身份阻断的形状）</b>：路径C 唯一需要补丁包的任务长这样——
 * PLATFORM 模式、生成成功、身份 fail-closed 阻断。若判据按 status 走，这条用例与模式B 的
 * BLOCKED 无法区分，正好会掩盖这次的错。</p>
 *
 * <p><b>为什么自己种、自己删</b>：本类没有 {@code @Transactional}（真实 HTTP 不加入测试事务），
 * 留着会在共享内存库里影响后续按状态/列表统计的用例。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PatchBundleAvailabilityApiTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Long requirementId;
    private Long withArtifactsId;
    private Long withoutArtifactsId;

    @BeforeEach
    void seedTasks() {
        requirementId = jdbcTemplate.queryForObject(
                "select id from requirement order by id limit 1", Long.class);
        assertNotNull(requirementId, "种子数据里必须有需求，否则无法构造任务");

        // 路径C 的真实形状：模式A 生成成功 → 身份阻断 → BLOCKED
        withArtifactsId = codeGenTaskRepository.save(task(requirementId, CodeGenMode.PLATFORM)).getId();
        // V42 之前的老任务 / 生成未产出：同状态但没有产物行
        withoutArtifactsId = codeGenTaskRepository.save(task(requirementId, CodeGenMode.PLATFORM)).getId();

        jdbcTemplate.update("insert into code_gen_file (id, task_id, file_path, content, sha256,"
                        + " change_hint, created_at) values (?, ?, ?, ?, ?, ?, ?)",
                idGenerator.nextId(), withArtifactsId,
                "src/main/java/com/bank/gen/ApiTestOnly.java",
                "package com.bank.gen;\n", "0".repeat(64), "create", Instant.now());
    }

    @AfterEach
    void removeSeededRows() {
        for (Long id : new Long[] {withArtifactsId, withoutArtifactsId}) {
            if (id != null) {
                jdbcTemplate.update("delete from code_gen_file where task_id = ?", id);
                jdbcTemplate.update("delete from code_gen_task where id = ?", id);
            }
        }
    }

    @Test
    @DisplayName("有落库产物 → patchBundleAvailable=true；没有 → false，且两者都在响应里")
    void patchBundleAvailabilityIsOnTheWire() throws Exception {
        JsonNode yes = detail(withArtifactsId);
        assertFalse(yes.path("patchBundleAvailable").isMissingNode(),
                "响应里必须有 patchBundleAvailable，否则界面拿到的是 undefined，下载入口永远不出现");
        assertTrue(yes.path("patchBundleAvailable").asBoolean(),
                "生成成功、产物已落库（BLOCKED 只是身份阻断）→ 必须能下补丁包");
        // 状态仍是 BLOCKED：这条字段不是为了改状态语义，而是让前端不必从状态猜
        assertEquals("BLOCKED", yes.path("status").asText());

        JsonNode no = detail(withoutArtifactsId);
        assertFalse(no.path("patchBundleAvailable").asBoolean(),
                "没有产物行 → 不能画出一个点了一定 409 的按钮");
    }

    /**
     * 列表端点也必须带上这个字段。
     *
     * <p><b>为什么单条详情不够</b>：详情和列表现在共用同一个私有 {@code toVO}，所以"字段没接线"
     * 这类洞在详情上就能抓到。但真正会漂的是<b>将来有人给列表单独写一个装配方法</b>——
     * 那时详情照样对、列表悄悄缺字段，页面上的按钮在列表入口里又消失一次。
     * 多断言一次列表端点，才能在这种变异下变红。</p>
     */
    @Test
    @DisplayName("列表端点同样带 patchBundleAvailable（防止列表另写一个装配方法）")
    void patchBundleAvailabilityIsAlsoOnTheListEndpoint() throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(login("admin"));
        ResponseEntity<byte[]> resp = restTemplate.exchange(
                "/api/v1/requirements/" + requirementId + "/code-gen/tasks",
                HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
        assertEquals(200, resp.getStatusCode().value(),
                resp.getBody() == null ? "" : new String(resp.getBody(), StandardCharsets.UTF_8));

        JsonNode rows = objectMapper.readTree(new String(resp.getBody(), StandardCharsets.UTF_8)).path("data");
        JsonNode withArtifacts = null;
        JsonNode withoutArtifacts = null;
        for (JsonNode row : rows) {
            if (row.path("id").asLong() == withArtifactsId) {
                withArtifacts = row;
            } else if (row.path("id").asLong() == withoutArtifactsId) {
                withoutArtifacts = row;
            }
        }
        assertNotNull(withArtifacts, "列表里必须能找到刚才种的那条任务");
        assertNotNull(withoutArtifacts);
        assertFalse(withArtifacts.path("patchBundleAvailable").isMissingNode(),
                "列表响应里缺这个字段：详情页有按钮、列表入口没有，用户看到的是两套事实");
        assertTrue(withArtifacts.path("patchBundleAvailable").asBoolean(),
                "列表里这条任务有产物却没标出来：说明列表另写了一套装配，字段只在一处生效");
        assertFalse(withoutArtifacts.path("patchBundleAvailable").asBoolean(),
                "没有产物的任务在列表里也被标成可导出");
    }

    private JsonNode detail(Long taskId) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(login("admin"));
        ResponseEntity<byte[]> resp = restTemplate.exchange("/api/v1/code-gen/tasks/" + taskId,
                HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
        assertEquals(200, resp.getStatusCode().value(),
                resp.getBody() == null ? "" : new String(resp.getBody(), StandardCharsets.UTF_8));
        return objectMapper.readTree(new String(resp.getBody(), StandardCharsets.UTF_8)).path("data");
    }

    private CodeGenTask task(Long requirementId, CodeGenMode mode) {
        CodeGenTask t = new CodeGenTask();
        t.setId(idGenerator.nextId());
        t.setRequirementId(requirementId);
        t.setMode(mode);
        t.setStatus(CodeGenStatus.BLOCKED);
        t.setBranchName("feature/patch-bundle-availability");
        t.setGitlabVerified(false);
        t.setCreatedAt(Instant.now());
        t.setUpdatedAt(Instant.now());
        return t;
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
