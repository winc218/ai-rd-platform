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

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * A7 / AC9：版本运维（换版 + 启停）只能由平台管理员做。
 *
 * <p>为什么权限必须单独收：{@code skill:update} 已经授给开发（role 3），
 * 而版本启停直接决定<b>下一个需求走哪个版本的提示词</b>。若复用那个点，
 * 等于把"改变生产行为"的能力随"改配置"一起放出去，且从权限列表上看不出区别。</p>
 *
 * <p>断言里同时检查"被拒时数据没变"——403 必须是<b>真的没执行</b>，
 * 不能是"先改了再报错"。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SkillVersionOpsApiTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private SkillRepository skillRepository;
    @Autowired
    private SkillVersionRepository skillVersionRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Skill skill;
    private SkillVersion v1;
    private SkillVersion v2;

    @BeforeEach
    void setUp() {
        skill = new Skill();
        skill.setId(idGenerator.nextId());
        skill.setSkillCode("version-ops-api-" + skill.getId());
        skill.setName("版本运维接口测试技能");
        skill.setStage(SkillStageEnum.SPEC_GENERATE);
        skill.setEnabled(true);
        skill.setIsDefault(false);
        skill.setSort(93);
        skill.setDefaultVersion("1.0.0");
        skill.setLatestVersion("2.0.0");
        skill.setCreatedAt(Instant.now());
        skill.setUpdatedAt(Instant.now());
        skillRepository.save(skill);

        v1 = saveVersion("1.0.0");
        v2 = saveVersion("2.0.0");
    }

    @Test
    @DisplayName("AC9 开发调版本启停 → 403，且版本状态未变")
    void developerCannotToggleVersion() {
        ResponseEntity<Map> resp = put(statusUrl(v2.getId()), Map.of("enabled", false), login("dev"));

        assertEquals(403, resp.getStatusCode().value(), "开发不得启停版本");
        assertEquals("ENABLED", reloadStatus(v2.getId()), "被拒时不得改动——403 必须是真的没执行");
    }

    @Test
    @DisplayName("AC9 开发调换版 → 403，且默认版本未变")
    void developerCannotSwitchDefaultVersion() {
        ResponseEntity<Map> resp = put(defaultVersionUrl(), Map.of("version", "2.0.0"), login("dev"));

        assertEquals(403, resp.getStatusCode().value(), "开发不得换版");
        assertEquals("1.0.0", skillRepository.findById(skill.getId()).orElseThrow().getDefaultVersion(),
                "被拒时不得改动");
    }

    @Test
    @DisplayName("AC9 QA 调换版 → 403（与 skill:update 无关，QA 本来也没有它）")
    void qaCannotSwitchDefaultVersion() {
        ResponseEntity<Map> resp = put(defaultVersionUrl(), Map.of("version", "2.0.0"), login("qa"));
        assertEquals(403, resp.getStatusCode().value());
    }

    @Test
    @DisplayName("未登录 → 401")
    void anonymousRejected() {
        assertEquals(401, put(defaultVersionUrl(), Map.of("version", "2.0.0"), null).getStatusCode().value());
        assertEquals(401, put(statusUrl(v2.getId()), Map.of("enabled", false), null).getStatusCode().value());
    }

    @Test
    @DisplayName("管理员换版 → 200，返回体含改前版本")
    void adminSwitchesVersion() {
        ResponseEntity<Map> resp = put(defaultVersionUrl(), Map.of("version", "2.0.0"), login("admin"));

        assertEquals(200, resp.getStatusCode().value());
        Map<?, ?> data = (Map<?, ?>) resp.getBody().get("data");
        assertNotNull(data, "必须返回结果体，不能只回 200 空体——否则前端没法显示'从哪个版本换过来'");
        assertEquals("1.0.0", data.get("previousVersion"));
        assertEquals("2.0.0", data.get("defaultVersion"));
        assertEquals("2.0.0", skillRepository.findById(skill.getId()).orElseThrow().getDefaultVersion());
    }

    @Test
    @DisplayName("管理员停用默认版本 → 200 且回执 blockedNextRun=true")
    void adminDisablesDefaultVersionWithWarning() {
        ResponseEntity<Map> resp = put(statusUrl(v1.getId()), Map.of("enabled", false), login("admin"));

        assertEquals(200, resp.getStatusCode().value());
        Map<?, ?> data = (Map<?, ?>) resp.getBody().get("data");
        assertNotNull(data);
        assertEquals(Boolean.TRUE, data.get("blockedNextRun"),
                "停的正是默认版本，回执必须告诉前端'下次装配会阻断'");
    }

    // ---------- helpers ----------

    private String statusUrl(Long versionId) {
        return "/api/v1/skills/" + skill.getId() + "/versions/" + versionId + "/status";
    }

    private String defaultVersionUrl() {
        return "/api/v1/skills/" + skill.getId() + "/default-version";
    }

    private ResponseEntity<Map> put(String url, Map<String, Object> body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.exchange(url, HttpMethod.PUT, new HttpEntity<>(body, headers), Map.class);
    }

    private String login(String username) {
        ResponseEntity<Map> resp = restTemplate.postForEntity(LOGIN_URL,
                Map.of("username", username, "password", "123456"), Map.class);
        assertEquals(200, resp.getStatusCode().value(), "登录失败：" + username);
        Map<?, ?> data = (Map<?, ?>) resp.getBody().get("data");
        assertNotNull(data, "登录响应缺少 data");
        return (String) data.get("token");
    }

    private SkillVersion saveVersion(String version) {
        SkillVersion v = new SkillVersion();
        v.setId(idGenerator.nextId());
        v.setSkillId(skill.getId());
        v.setVersion(version);
        v.setStatus("ENABLED");
        v.setPromptTemplate("你是需求解析助手 " + version);
        v.setContentSha256(SkillContentHash.sha256("你是需求解析助手 " + version));
        v.setTemplateSha256(SkillContentHash.sha256("你是需求解析助手 " + version));
        skillVersionRepository.save(v);
        return v;
    }

    private String reloadStatus(Long id) {
        return skillVersionRepository.findById(id).orElseThrow().getStatus();
    }
}
