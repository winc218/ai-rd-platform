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
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 表态报文 → Controller → Service 这一段（设计 §4.3 / §4.4）。<b>门禁开启 + 真实 HTTP</b>。
 *
 * <p><b>为什么必须走真实 HTTP</b>：{@code AcDeclaration} 是 record，body 省略（{@code {}}）
 * 与"根本没有 body"在 Spring 里是两条不同的路径（{@code @RequestBody(required=false)}）。
 * 服务层单测直接把对象传进去，无论怎么写都证明不了"前端发过来的这段 JSON 能落成这个对象"。
 * 而报文解析失败的症状是 415/400，与服务层的业务 400 长得一样——不起 HTTP 就分不开。</p>
 *
 * <p><b>为什么断言从库里/响应里读回</b>：响应体是 {@code toVO} 重新组装的，
 * 只有回查才能真正证明依据落库了。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.acceptance.gate.enabled=true")
class AcceptanceApiTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";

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
        requirement = AcceptanceFixture.requirement(requirementRepository, "api");
        story = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "api");
        ac = AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "api");
    }

    @AfterEach
    void cleanUp() {
        // 真实 HTTP 不在测试事务里：自己种的行自己删（共享内存库，留着会污染别人的统计）
        jdbc.update("delete from acceptance_basis where ac_id = ?", ac.getId());
        jdbc.update("delete from acceptance_criteria where user_story_id = ?", story.getId());
        jdbc.update("delete from audit_log where requirement_id = ?", requirement.getId());
        jdbc.update("delete from user_story where id = ?", story.getId());
        jdbc.update("delete from requirement where id = ?", requirement.getId());
    }

    @Test
    @DisplayName("开启态：{\"basis\":[MANUAL]} 经 HTTP 落库 → 200 且返回 C 态与依据明细")
    void manualDeclarationOverHttp() throws Exception {
        String token = login("admin");
        String body = "{\"basis\":[{\"kind\":\"MANUAL\","
                + "\"statement\":\"演示会现场逐条走查通过，参与人：张三、李四\","
                + "\"refText\":\"MTG-2026-11-26\"}]}";

        ResponseEntity<byte[]> resp = put(token, "/api/v1/acs/" + ac.getId() + "/accept", body);
        assertEquals(200, resp.getStatusCode().value(), text(resp));

        JsonNode data = json(text(resp)).path("data");
        assertEquals("C_ACCEPTED_WITH_BASIS", data.path("acceptanceState").asText(),
                "响应必须带六态名（前端零字面量，状态只能来自后端）：" + text(resp));
        assertEquals(1, data.path("basisCount").asInt(), "挂了几条依据必须由后端算好：" + text(resp));

        Long rows = jdbc.queryForObject("select count(*) from acceptance_basis where ac_id = ?",
                Long.class, ac.getId());
        assertEquals(1L, rows, "报文里的依据必须真的落库");
    }

    @Test
    @DisplayName("开启态：空 body 验收 → 400，文案给出两个选项与配置键")
    void missingDeclarationOverHttpIsBadRequest() throws Exception {
        String token = login("admin");
        ResponseEntity<byte[]> resp = put(token, "/api/v1/acs/" + ac.getId() + "/accept", "{}");
        String payload = text(resp);

        assertEquals(400, resp.getStatusCode().value(), payload);
        assertTrue(payload.contains("验收必须表态"), "必须说清「要表态」：" + payload);
        assertTrue(payload.contains("挂至少一条验收依据"), "必须给出选项①：" + payload);
        assertTrue(payload.contains("app.acceptance.gate.enabled"), "必须点名配置键：" + payload);
    }

    @Test
    @DisplayName("开启态：补挂依据经 HTTP 追加到当前轮（basis 从 1 条变 2 条）")
    void appendBasisOverHttp() throws Exception {
        String token = login("admin");
        assertEquals(200, put(token, "/api/v1/acs/" + ac.getId() + "/accept",
                "{\"basis\":[{\"kind\":\"MANUAL\",\"statement\":\"第一次的依据\"}]}").getStatusCode().value());

        ResponseEntity<byte[]> resp = put(token, "/api/v1/acs/" + ac.getId() + "/bases",
                "{\"basis\":[{\"kind\":\"MANUAL\",\"statement\":\"补挂的依据\"}]}");
        assertEquals(200, resp.getStatusCode().value(), text(resp));
        assertEquals(2, json(text(resp)).path("data").path("basisCount").asInt(),
                "补挂后 basisCount 应为 2：" + text(resp));

        Long rows = jdbc.queryForObject("select count(*) from acceptance_basis where ac_id = ?",
                Long.class, ac.getId());
        assertEquals(2L, rows);

        ResponseEntity<byte[]> bases = get(token, "/api/v1/acs/" + ac.getId() + "/bases");
        assertEquals(2, json(text(bases)).path("data").size(),
                "明细端点必须能看到 2 条：" + text(bases));
    }

    @Test
    @DisplayName("列表接口 /acs：开启态只多 3 个键（state / basisCount / pendingReason），不内嵌依据明细")
    void listAcsCarriesCompactState() throws Exception {
        String token = login("admin");
        assertEquals(200, put(token, "/api/v1/acs/" + ac.getId() + "/accept",
                "{\"exempt\":{\"reason\":\"本条为文案类验收条件，交付物为需规正文本身\"}}").getStatusCode().value());

        ResponseEntity<byte[]> resp = get(token, "/api/v1/user-stories/" + story.getId() + "/acs");
        assertEquals(200, resp.getStatusCode().value(), text(resp));
        JsonNode list = json(text(resp)).path("data");
        assertEquals(1, list.size());
        JsonNode vo = list.get(0);
        assertEquals("D_ACCEPTED_EXEMPT", vo.path("acceptanceState").asText(), text(resp));
        assertEquals(0, vo.path("basisCount").asInt(), "D 态的依据条数必须是 0（免证不进依据表）");
        assertTrue(vo.path("pendingReason").isNull(), "D 态满足门禁，pendingReason 必须为 null");
        assertFalse(vo.has("basis"), "/acs 是列表接口，不得内嵌依据明细（那是 /acs/{id}/bases 的事）");
        assertFalse(vo.has("exemptReason"), "exemptReason 不在本轮裁决的 3 个扩展字段里：" + text(resp));
    }

    @Test
    @DisplayName("依据明细端点 GET /acs/{id}/bases：返回该 AC 的依据行（含人工声明的整句）")
    void basesEndpointReturnsBasisRows() throws Exception {
        String token = login("admin");
        assertEquals(200, put(token, "/api/v1/acs/" + ac.getId() + "/accept",
                "{\"basis\":[{\"kind\":\"MANUAL\",\"statement\":\"演示会现场逐条走查通过\","
                        + "\"refText\":\"MTG-2026-11-26\"}]}").getStatusCode().value());

        ResponseEntity<byte[]> resp = get(token, "/api/v1/acs/" + ac.getId() + "/bases");
        assertEquals(200, resp.getStatusCode().value(), text(resp));
        JsonNode rows = json(text(resp)).path("data");
        assertEquals(1, rows.size(), text(resp));
        assertEquals("MANUAL", rows.get(0).path("kind").asText());
        assertEquals("人工声明", rows.get(0).path("kindLabel").asText());
        assertTrue(rows.get(0).path("stateStatement").asText().contains("平台未核实"),
                "人工声明的整句必须由后端给，并明说平台未核实；实际："
                        + rows.get(0).path("stateStatement").asText());
        assertEquals("MTG-2026-11-26", rows.get(0).path("refText").asText());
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

    private ResponseEntity<byte[]> put(String token, String url, String json) {
        return restTemplate.exchange(url, HttpMethod.PUT, entity(token, json), byte[].class);
    }

    private ResponseEntity<byte[]> get(String token, String url) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
    }

    private HttpEntity<String> entity(String token, String json) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        return new HttpEntity<>(json, headers);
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
