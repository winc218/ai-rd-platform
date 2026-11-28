package com.bank.aird.controller;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Feature;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.SourceEnum;
import com.bank.aird.repository.FeatureRepository;
import com.bank.aird.repository.UserStoryRepository;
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
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 牵头人可清空（30 号文 §6.3）：{@code PUT {"leaderId": null}} 必须<b>真的清空</b>，
 * 而不带该键时必须<b>原值保留</b>。
 *
 * <p><b>为什么必须走真实 HTTP</b>：缺陷就长在「报文 → Controller → Service」这一段。
 * {@code toLong(null)} 把「键不存在」与「键存在但值是 null」压成同一个 {@code null}，
 * 再被 service 的 {@code if (leader != null)} 吃掉。服务层单测直接调
 * {@code featureService.update(..., null)} 无论怎么写都证明不了这件事——它压根看不到「键在不在」。</p>
 *
 * <p><b>为什么断言从库里读回</b>：响应体是 {@code toVO} 重新组装的，就算 service 没写库，
 * 只要 VO 拿到的实体还是同一个内存对象被改过，响应也会「看起来对」。只有回查才能证明写下去了。</p>
 *
 * <p><b>这两条用例分工</b>：{@code clearsWhenExplicitNull} 守缺陷（旧实现下成立不了）；
 * {@code keepsWhenKeyAbsent} 防我改过头——把「没传」也当成清空。第二条在旧实现下是绿的，
 * 它不守缺陷，守的是修法本身。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LeaderIdClearableApiTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private FeatureRepository featureRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Long requirementId;
    private Long originalLeader;
    private Long featureId;
    private Long storyId;

    @BeforeEach
    void seed() {
        requirementId = jdbcTemplate.queryForObject(
                "select id from requirement order by id limit 1", Long.class);
        assertNotNull(requirementId, "种子数据里必须有需求，否则无法构造特性/故事");
        originalLeader = jdbcTemplate.queryForObject(
                "select id from users order by id limit 1", Long.class);
        assertNotNull(originalLeader, "种子数据里必须有用户，否则无法设牵头人");

        Feature f = new Feature();
        f.setId(idGenerator.nextId());
        f.setCode("F-CLR-" + idGenerator.nextId());
        f.setRequirementId(requirementId);
        f.setName("牵头人可清空-特性");
        f.setDescription("夹具");
        f.setLeader(originalLeader);
        f.setSource(SourceEnum.MANUAL_EDITED);
        f.setCreatedAt(Instant.now());
        f.setUpdatedAt(Instant.now());
        featureId = featureRepository.save(f).getId();

        UserStory s = new UserStory();
        s.setId(idGenerator.nextId());
        s.setCode("US-CLR-" + idGenerator.nextId());
        s.setRequirementId(requirementId);
        s.setTitle("牵头人可清空-故事");
        s.setDescription("夹具");
        s.setLeader(originalLeader);
        s.setSource(SourceEnum.MANUAL_EDITED);
        s.setCreatedAt(Instant.now());
        s.setUpdatedAt(Instant.now());
        storyId = userStoryRepository.save(s).getId();
    }

    @AfterEach
    void cleanUp() {
        // 真实 HTTP 不加入测试事务，自己种的行自己删（共享内存库，留着会污染后续统计用例）
        jdbcTemplate.update("delete from user_story where id = ?", storyId);
        jdbcTemplate.update("delete from feature_phase_record where feature_id = ?", featureId);
        jdbcTemplate.update("delete from feature where id = ?", featureId);
    }

    // ---------- 判据 1：显式 null 必须清空（守缺陷的那条） ----------

    @Test
    @DisplayName("特性：PUT leaderId=null 后库里 leader 为 NULL")
    void featureClearsLeaderWhenExplicitNull() throws Exception {
        String token = login("admin");
        ResponseEntity<byte[]> resp = put(token, "/api/v1/features/" + featureId,
                "{\"leaderId\": null}");

        assertEquals(200, resp.getStatusCode().value(), text(resp));
        assertEquals(0, json(text(resp)).path("code").asInt(), "接口必须真的成功：" + text(resp));

        Long stored = jdbcTemplate.queryForObject(
                "select leader from feature where id = ?", Long.class, featureId);
        assertNull(stored, "显式传 null 必须真的清空（旧实现返回 200 但库里一个字节都没变）");
    }

    @Test
    @DisplayName("故事：PUT leaderId=null 后库里 leader 为 NULL")
    void storyClearsLeaderWhenExplicitNull() throws Exception {
        String token = login("admin");
        ResponseEntity<byte[]> resp = put(token, "/api/v1/user-stories/" + storyId,
                "{\"leaderId\": null}");

        assertEquals(200, resp.getStatusCode().value(), text(resp));
        assertEquals(0, json(text(resp)).path("code").asInt(), "接口必须真的成功：" + text(resp));

        Long stored = jdbcTemplate.queryForObject(
                "select leader from user_story where id = ?", Long.class, storyId);
        assertNull(stored, "显式传 null 必须真的清空");
    }

    // ---------- 判据 2：不带该键必须原值保留（防改过头） ----------

    @Test
    @DisplayName("特性：PUT 不带 leaderId 键时 leader 原值保留")
    void featureKeepsLeaderWhenKeyAbsent() throws Exception {
        String token = login("admin");
        ResponseEntity<byte[]> resp = put(token, "/api/v1/features/" + featureId,
                "{\"name\": \"只改个名字\"}");

        assertEquals(200, resp.getStatusCode().value(), text(resp));
        Long stored = jdbcTemplate.queryForObject(
                "select leader from feature where id = ?", Long.class, featureId);
        assertEquals(originalLeader, stored, "没传这个键 = 不表态，必须原值保留（不能当成清空）");
    }

    @Test
    @DisplayName("故事：PUT 不带 leaderId 键时 leader 原值保留")
    void storyKeepsLeaderWhenKeyAbsent() throws Exception {
        String token = login("admin");
        ResponseEntity<byte[]> resp = put(token, "/api/v1/user-stories/" + storyId,
                "{\"title\": \"只改个标题\"}");

        assertEquals(200, resp.getStatusCode().value(), text(resp));
        Long stored = jdbcTemplate.queryForObject(
                "select leader from user_story where id = ?", Long.class, storyId);
        assertEquals(originalLeader, stored, "没传这个键 = 不表态，必须原值保留");
    }

    /** 显式传一个非空 id 仍要能改（防止为了支持清空而把赋值整段删掉）。 */
    @Test
    @DisplayName("特性：PUT 带 leaderId=新值 仍能改")
    void featureStillAssignsLeader() throws Exception {
        String token = login("admin");
        Long another = jdbcTemplate.queryForObject(
                "select id from users where id <> ? order by id limit 1", Long.class, originalLeader);
        assertNotNull(another, "需要第二个用户");

        ResponseEntity<byte[]> resp = put(token, "/api/v1/features/" + featureId,
                "{\"leaderId\": " + another + "}");
        assertEquals(200, resp.getStatusCode().value(), text(resp));
        Long stored = jdbcTemplate.queryForObject(
                "select leader from feature where id = ?", Long.class, featureId);
        assertEquals(another, stored, "正常赋值必须照旧生效");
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
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.exchange(url, HttpMethod.PUT, new HttpEntity<>(json, headers), byte[].class);
    }

    /** 响应体按 UTF-8 解——中文业务提示必须能原样读出来。 */
    private String text(ResponseEntity<byte[]> resp) {
        byte[] bytes = resp.getBody();
        assertTrue(bytes != null, "响应体不应为空");
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private JsonNode json(String body) throws Exception {
        return objectMapper.readTree(body);
    }
}
