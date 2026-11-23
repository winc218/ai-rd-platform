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
 * {@code GET /code-gen/tasks/{id}} 必须真的返回 {@code verifyReason} / {@code verifyAt}。
 *
 * <p><b>为什么单独一条走真实 HTTP</b>：本仓有过「列建了、字段加了、没人 set」的先例
 * （{@code retryableState} 加在 VO 上却没人填，前端按钮因此永远画得出来）。服务层用例只能证明
 * 实体上写进去了，证明不了<b>接口响应里有没有</b>——而「关掉页面就看不到原因」正是这次的病，
 * 修完如果 VO 没接上，症状一模一样。</p>
 *
 * <p><b>为什么自己种一条任务再删</b>：本类没有 {@code @Transactional}（真实 HTTP 请求不会加入
 * 测试事务），所以必须自己收拾，否则会往共享内存库里留一条 status=BLOCKED_VERIFY_FAILED 的任务，
 * 影响后续按列表/状态统计的用例。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class VerifyReasonApiTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";

    private static final String REASON =
            "提交作者与登记牵头人不一致（实际：someone-else@evil.example，应为：qa@abc-bank.com），回查失败";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Long taskId;
    private final Instant verifyAt = Instant.parse("2026-11-23T10:00:00Z");

    @BeforeEach
    void seedBlockedTask() {
        Long requirementId = jdbcTemplate.queryForObject(
                "select id from requirement order by id limit 1", Long.class);
        assertNotNull(requirementId, "种子数据里必须有需求，否则无法构造任务");

        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(requirementId);
        task.setMode(CodeGenMode.LOCAL);
        task.setStatus(CodeGenStatus.BLOCKED_VERIFY_FAILED);
        task.setBranchName("feature/verify-reason-api");
        task.setGitlabVerified(false);
        task.setVerifyReason(REASON);
        task.setVerifyAt(verifyAt);
        task.setLastVerifyAt(verifyAt);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        taskId = codeGenTaskRepository.save(task).getId();
    }

    @AfterEach
    void removeSeededTask() {
        if (taskId != null) {
            jdbcTemplate.update("delete from code_gen_task where id = ?", taskId);
        }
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

    @Test
    void taskDetailReturnsVerifyReasonAndVerifyAt() throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(login("admin"));

        ResponseEntity<byte[]> resp = restTemplate.exchange(
                "/api/v1/code-gen/tasks/" + taskId, HttpMethod.GET,
                new HttpEntity<>(headers), byte[].class);
        assertEquals(200, resp.getStatusCode().value(),
                resp.getBody() == null ? "" : new String(resp.getBody(), StandardCharsets.UTF_8));

        JsonNode data = objectMapper.readTree(new String(resp.getBody(), StandardCharsets.UTF_8)).path("data");
        assertFalse(data.path("verifyReason").isMissingNode(),
                "响应里必须有 verifyReason（否则界面还是只能说「回查失败」）");
        assertEquals(REASON, data.path("verifyReason").asText(),
                "原因要原样返回，不能加工/截断成别的说法");
        assertTrue(data.path("verifyReason").asText().contains("实际")
                        && data.path("verifyReason").asText().contains("应为"),
                "「实际 vs 应为」是这条字段存在的唯一理由：" + data.path("verifyReason").asText());
        assertFalse(data.path("verifyAt").isMissingNode(), "响应里必须有 verifyAt");
        assertFalse(data.path("verifyAt").isNull(), "结论时间不能是 null");
        // 状态标签仍是「回查失败阻断」——原因补充它，不替代它
        assertEquals("BLOCKED_VERIFY_FAILED", data.path("status").asText());
    }
}
