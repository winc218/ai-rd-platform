package com.bank.aird.controller;

import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.AcceptGateState;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.support.AcceptanceFixture;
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
 * 汇总端点 {@code GET /requirements/{id}/acceptance-summary}（设计 §9 T-F 的 F1、F3）。开启态真实 HTTP。
 *
 * <p><b>F1 的关键是"不截断"</b>：409 文案里只列前 5 条，但清单必须全量——PRD 允许前端折叠，
 * 不允许看不到。所以这里造 12 条 A 态 AC，断言 {@code blocking} 长度是 12 而不是 5。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.acceptance.gate.enabled=true")
class AcceptanceSummaryApiTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";
    private static final Long SPRINT_ID = 7_777_004L;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private AcceptanceCriteriaRepository acRepository;

    private Requirement requirement;

    @BeforeEach
    void seed() {
        requirement = AcceptanceFixture.reportPending(requirementRepository, "summary-api");
        // 12 条 A 态 AC（一条故事一条 AC：验收要求故事内全澄清，混放会造不出 A 态）
        for (int i = 0; i < 12; i++) {
            UserStory story = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                    SPRINT_ID, "s" + i);
            AcceptanceFixture.ac(acRepository, story.getId(), "c" + i, AcStatus.NOT_CLARIFIED, null);
        }
        // 一条 E 态：让 blockingByPriorAccept = counts[E] + counts[F] 有非零值可验
        UserStory storyE = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, "e");
        AcceptanceCriteria acE = AcceptanceFixture.clarifiedAc(acRepository, storyE.getId(), "e");
        acE.setAcceptedBy(1L);
        acE.setAcceptedAt(Instant.now());
        acE.setAcceptRound(1);
        acE.setGateAtAccept(AcceptGateState.GATE_OFF);
        acRepository.save(acE);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("delete from acceptance_basis where ac_id in "
                + "(select id from acceptance_criteria where user_story_id in "
                + "(select id from user_story where requirement_id = ?))", requirement.getId());
        jdbc.update("delete from acceptance_criteria where user_story_id in "
                + "(select id from user_story where requirement_id = ?)", requirement.getId());
        jdbc.update("delete from user_story where requirement_id = ?", requirement.getId());
        jdbc.update("delete from requirement where id = ?", requirement.getId());
    }

    @Test
    @DisplayName("F1 counts 七键、blocking 不截断（12 条全量）、blockingByPriorAccept == E+F")
    void summaryReturnsFullBlockingList() throws Exception {
        String token = login("admin");
        ResponseEntity<byte[]> resp = get(token, "/api/v1/requirements/" + requirement.getId()
                + "/acceptance-summary");
        assertEquals(200, resp.getStatusCode().value(), text(resp));

        JsonNode data = json(text(resp)).path("data");
        assertEquals(7, data.path("counts").size(), "counts 必须七键齐全：" + text(resp));
        assertEquals(12, data.path("counts").path("A_NOT_CLARIFIED").asLong());
        assertEquals(1, data.path("counts").path("E_ACCEPTED_GATE_OFF").asLong());
        assertEquals(13, data.path("blocking").size(),
                "blocking 必须全量返回（12 条 A + 1 条 E）；截断成 5 条就是「看不到」：" + text(resp));
        assertEquals(data.path("counts").path("E_ACCEPTED_GATE_OFF").asLong()
                        + data.path("counts").path("F_ACCEPTED_BEFORE_MECHANISM").asLong(),
                data.path("blockingByPriorAccept").asLong(),
                "blockingByPriorAccept 必须恒等于 E+F");
        assertEquals(0, data.path("blockingByNoSprint").asInt(), "本夹具的故事都入了迭代");
        assertEquals(13, data.path("total").asInt());
        assertEquals(1, data.path("accepted").asInt(), "已验收数 = acceptedAt 非空（含 E 态）");

        // 每条 blocking 都带 stateLabel（前端零字面量）
        JsonNode first = data.path("blocking").get(0);
        assertFalse(first.path("stateLabel").asText().isBlank(), "blocking 元素必须带 stateLabel：" + first);
        assertTrue(first.path("hasAcceptEntry").asBoolean(), "入了迭代 → 有验收入口");
    }

    @Test
    @DisplayName("F3 需求不存在 → 404，且文案含「需求不存在」（区别于关闭态的「未启用」）")
    void missingRequirementIs404() throws Exception {
        String token = login("admin");
        ResponseEntity<byte[]> resp = get(token,
                "/api/v1/requirements/999999999999999/acceptance-summary");
        String payload = text(resp);

        assertEquals(404, resp.getStatusCode().value(), payload);
        assertTrue(payload.contains("需求不存在"),
                "id 错的文案必须说「需求不存在」，与「未启用」区分开：" + payload);
        assertFalse(payload.contains("未启用"), "这是 id 错了，不是开关没开：" + payload);
    }

    // ---------- helpers ----------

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

    private ResponseEntity<byte[]> get(String token, String url) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
    }

    private String text(ResponseEntity<byte[]> resp) {
        byte[] bytes = resp.getBody();
        assertTrue(bytes != null, "响应体不应为空");
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private JsonNode json(String payload) throws Exception {
        return objectMapper.readTree(payload);
    }
}
