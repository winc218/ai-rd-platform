package com.bank.aird.controller;

import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>关闭态的 HTTP 形状</b>（默认配置，{@code gate.enabled=false}）。真实 HTTP + 真实鉴权。
 *
 * <p>两条断言分别守住两件不同的事：</p>
 * <ol>
 *   <li>{@code GET /acs/{id}/bases} → <b>404</b>：与 {@code /acceptance-summary} 同口径
 *       （"这套数据在本部署里不存在"，不是"查不到"）。服务层抛 {@code notFound} 也会映射成 404，
 *       但只有走 HTTP 才能证明**全局异常处理真的把它翻成了 404 而不是 500**。</li>
 *   <li>{@code GET /user-stories/{id}/acs} 的响应 key 集合 <b>恰好 12 个</b>：
 *       服务层断言（{@code AcceptanceGateOffZeroDriftTest}）证明的是 Map 的形状，
 *       这里证明的是 Jackson 序列化之后<b>真的没有多出字段</b>——中间任何 {@code @JsonInclude}
 *       或 VO 包装都会在这里现形。</li>
 * </ol>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AcceptanceBasesDisabledApiTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";

    private static final List<String> LEGACY_KEYS = List.of(
            "id", "userStoryId", "code", "content", "status", "statusLabel",
            "clarifiedBy", "clarifiedByName", "clarifiedAt",
            "acceptedBy", "acceptedByName", "acceptedAt");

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
    private UserStory story;
    private AcceptanceCriteria ac;

    @BeforeEach
    void seed() {
        requirement = AcceptanceFixture.requirement(requirementRepository, "disabled-api");
        story = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "disabled-api");
        ac = AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "disabled-api");
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("delete from acceptance_basis where ac_id = ?", ac.getId());
        jdbc.update("delete from acceptance_criteria where user_story_id = ?", story.getId());
        jdbc.update("delete from user_story where id = ?", story.getId());
        jdbc.update("delete from requirement where id = ?", requirement.getId());
    }

    @Test
    @DisplayName("关闭态 GET /acs/{id}/bases → 404，且文案说清是「本部署未启用」而不是「查不到」")
    void basesEndpointIs404WhenGateDisabled() throws Exception {
        String token = login("admin");
        ResponseEntity<byte[]> resp = get(token, "/api/v1/acs/" + ac.getId() + "/bases");
        String payload = text(resp);

        assertEquals(404, resp.getStatusCode().value(), payload);
        assertTrue(payload.contains("未启用"),
                "关闭态的 404 必须说清是「没有这套数据」，不是「这条 AC 不存在」：" + payload);
        assertTrue(payload.contains("app.acceptance.gate.enabled"),
                "必须点名配置键，否则排障的人会去查 id：" + payload);
    }

    @Test
    @DisplayName("关闭态 GET /requirements/{id}/acceptance-summary → 404（D3），且与「需求不存在」文案可区分")
    void summaryEndpointIs404WhenGateDisabled() throws Exception {
        String token = login("admin");
        ResponseEntity<byte[]> resp = get(token,
                "/api/v1/requirements/" + requirement.getId() + "/acceptance-summary");
        String payload = text(resp);

        assertEquals(404, resp.getStatusCode().value(), payload);
        assertTrue(payload.contains("未启用"), "关闭态必须是「未启用」：" + payload);
        assertFalse(payload.contains("需求不存在"),
                "这条需求是存在的，不能报「需求不存在」（两种 404 必须分得开）：" + payload);
    }

    @Test
    @DisplayName("关闭态 GET /user-stories/{id}/acs → 恰好 12 个字段（序列化后逐字段核对）")
    void acsResponseHasExactlyLegacyKeysWhenGateDisabled() throws Exception {
        String token = login("admin");
        ResponseEntity<byte[]> resp = get(token, "/api/v1/user-stories/" + story.getId() + "/acs");
        assertEquals(200, resp.getStatusCode().value(), text(resp));

        JsonNode list = json(text(resp)).path("data");
        assertEquals(1, list.size(), text(resp));
        List<String> keys = new ArrayList<>();
        list.get(0).fieldNames().forEachRemaining(keys::add);

        assertEquals(LEGACY_KEYS, keys,
                "关闭态的 /acs 必须与改造前逐字段相同（顺序也一致）。实际：" + keys
                        + "；多出来的字段会直接把「关掉就是老系统」这条性质破掉");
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
