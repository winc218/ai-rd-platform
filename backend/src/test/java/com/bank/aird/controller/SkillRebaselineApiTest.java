package com.bank.aird.controller;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Skill;
import com.bank.aird.entity.SkillVersion;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.repository.SkillRepository;
import com.bank.aird.repository.SkillVersionRepository;
import com.bank.aird.service.skill.SkillContentHash;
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

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0-2b 判据 B4：重建基线**只能**由平台管理员调用。
 *
 * <p>这条为什么必须测：rebaseline 是本系统里唯一"合法化既有内容"的动作——它能解除 A4 的 422。
 * 若权限写松了，一个开发人员改库之后自己签一次基线，篡改就洗白了，而审计里只留一条
 * 「某某做了 rebaseline」，看不出他是否就是改内容的人。</p>
 *
 * <p>权限点 {@code skill:rebaseline} 由 V50 单独登记，只授 role 1（管理员）。
 * 刻意<b>不</b>复用 {@code skill:update}：那个点是"改配置"，授给开发是正常运营动作，
 * 一旦复用，就等于顺手把"合法化篡改"也授出去了。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SkillRebaselineApiTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private SkillRepository skillRepository;
    @Autowired
    private SkillVersionRepository skillVersionRepository;
    @Autowired
    private IdGenerator idGenerator;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Skill skill;
    private SkillVersion version;

    @BeforeEach
    void setUp() {
        String body = "你是需求解析助手。";
        skill = new Skill();
        skill.setId(idGenerator.nextId());
        skill.setSkillCode("rebaseline-api-" + skill.getId());
        skill.setName("基线接口测试技能");
        skill.setStage(SkillStageEnum.SPEC_GENERATE);
        skill.setEnabled(true);
        skill.setIsDefault(false);
        skill.setSort(97);
        skill.setCreatedAt(Instant.now());
        skill.setUpdatedAt(Instant.now());
        skillRepository.save(skill);

        version = new SkillVersion();
        version.setId(idGenerator.nextId());
        version.setSkillId(skill.getId());
        version.setVersion("1.0.0");
        version.setStatus("ENABLED");
        version.setPromptTemplate(body);
        version.setContentSha256(SkillContentHash.sha256(body));
        // 基线故意写成"被改过"的状态：管理员签一次才应该恢复一致
        version.setTemplateSha256(SkillContentHash.sha256("被改过的旧正文"));
        skillVersionRepository.save(version);
    }

    @Test
    @DisplayName("B4 开发人员调用 → 403，且基线不被改动")
    void developerIsForbidden() {
        String before = reloadHash();

        ResponseEntity<Map> resp = post("/api/v1/skills/" + skill.getId() + "/versions/" + version.getId() + "/rebaseline",
                login("dev"));

        assertEquals(403, resp.getStatusCode().value(), "开发人员不得重建基线");
        assertEquals(before, reloadHash(), "被拒时不得改动基线（403 必须是真的没执行）");
    }

    @Test
    @DisplayName("B4 QA 调用 → 403")
    void qaIsForbidden() {
        ResponseEntity<Map> resp = post("/api/v1/skills/" + skill.getId() + "/versions/" + version.getId() + "/rebaseline",
                login("qa"));
        assertEquals(403, resp.getStatusCode().value());
    }

    @Test
    @DisplayName("未登录 → 401")
    void anonymousIsRejected() {
        ResponseEntity<Map> resp = post("/api/v1/skills/" + skill.getId() + "/versions/" + version.getId() + "/rebaseline",
                null);
        assertEquals(401, resp.getStatusCode().value());
    }

    @Test
    @DisplayName("管理员调用 → 200，基线被更新为当前正文")
    void adminSucceeds() {
        ResponseEntity<Map> resp = post("/api/v1/skills/" + skill.getId() + "/versions/" + version.getId() + "/rebaseline",
                login("admin"));

        assertEquals(200, resp.getStatusCode().value());
        Map<?, ?> data = (Map<?, ?>) resp.getBody().get("data");
        assertNotNull(data, "必须返回结果体，不能只回 200 空体");
        assertEquals(Boolean.TRUE, data.get("changed"));
        assertEquals(SkillContentHash.sha256("你是需求解析助手。"), reloadHash(),
                "基线必须更新为当前正文的哈希");
    }

    // ---------- helpers ----------

    private ResponseEntity<Map> post(String url, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.exchange(url, HttpMethod.POST, new HttpEntity<>(headers), Map.class);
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

    private String reloadHash() {
        return jdbcTemplate.queryForObject(
                "select template_sha256 from skill_version where id = ?", String.class, version.getId());
    }
}
