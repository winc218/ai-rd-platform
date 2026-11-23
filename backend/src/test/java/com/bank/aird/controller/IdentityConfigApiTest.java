package com.bank.aird.controller;

import com.bank.aird.config.GitIdentityConfig;
import com.bank.aird.service.identity.GitIdentityValidator;
import com.bank.aird.service.identity.IdentityConfigService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code GET/PUT /api/v1/system/identity-config} 的 <b>真实 HTTP 契约</b>。
 *
 * <p>服务层用例证明的是「逻辑对」，证明不了「字段真的出现在报文里」和「权限真的挂在方法上」。
 * 这两件事恰恰是最容易在评审里被当成已完成、上线后由运维发现的：字段名不一致（前端读
 * {@code source} 而报文里是 {@code allowedDomainsSource}）、权限点写成 {@code system:codegen}
 * 之类的笔误，编译器都不拦。</p>
 *
 * <p><b>为什么必须自己清理 {@code identity_config}</b>：本类走真实 HTTP、类上没有
 * {@code @Transactional}，PUT 会真的写行。留一行下来，之后跑的全量里所有上下文只要重建就会读到
 * 它（本次改动之前就有过「测试留下配置行」的事故）。所以 {@code @BeforeEach} 先清空、
 * {@code @AfterEach} 再清空并把内存值还原。</p>
 *
 * <p>断言口径：只断言「不是 401/403」用来判权限，成功/失败则按业务码断言（admin 200、
 * 非法条目 400、非管理员 403）——403 发生在方法进入之前，与 400 天然可区分。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdentityConfigApiTest {

    private static final String API = "/api/v1/system/identity-config";
    private static final String LOGIN_URL = "/api/v1/auth/login";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private GitIdentityConfig gitIdentityConfig;
    @Autowired
    private IdentityConfigService identityConfigService;
    @Autowired
    private GitIdentityValidator validator;

    /** yml 里的默认后缀（还原用，读真值而不是硬编码一份）。 */
    @Value("${app.git-identity.allowed-domains:abc-bank.com}")
    private String ymlDefaultDomains;

    private String originalAllowedDomains;
    private boolean originalEnforceDomain;

    @BeforeEach
    void resetToYmlDefault() {
        originalAllowedDomains = gitIdentityConfig.getAllowedDomains();
        originalEnforceDomain = gitIdentityConfig.isEnforceDomain();
        // 先清库再重载：保证「库里没有行」的起点是本类自己造的，不依赖上一个用例的收尾。
        jdbcTemplate.update("delete from identity_config");
        identityConfigService.loadPersisted();
        gitIdentityConfig.setAllowedDomains(ymlDefaultDomains);
    }

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("delete from identity_config");
        // 本类走真实 HTTP，审计行会真的落库；留着会给后续用例（尤其是审计检索类）攒噪音。
        jdbcTemplate.update("delete from audit_log where action = 'IDENTITY_CONFIG_UPDATE'");
        gitIdentityConfig.setAllowedDomains(originalAllowedDomains);
        gitIdentityConfig.setEnforceDomain(originalEnforceDomain);
        identityConfigService.loadPersisted();
    }

    /** 登录并取 JWT（演示账号密码均为 123456）。 */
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

    private ResponseEntity<byte[]> get(String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.exchange(API, HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
    }

    private ResponseEntity<byte[]> put(String token, String json) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.exchange(API, HttpMethod.PUT, new HttpEntity<>(json, headers), byte[].class);
    }

    /** 响应体用 byte[] 收，再按 UTF-8 解——中文业务提示必须能原样读出来。 */
    private String text(ResponseEntity<byte[]> resp) {
        byte[] bytes = resp.getBody();
        return bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8);
    }

    private JsonNode json(String body) throws Exception {
        return objectMapper.readTree(body);
    }

    /** 把 {@code allowedDomains} 数组节点转成 List（不比较 JSON 文本，避免空格/转义干扰判据）。 */
    private List<String> domainsOf(JsonNode data) {
        List<String> out = new java.util.ArrayList<>();
        JsonNode arr = data.path("allowedDomains");
        assertTrue(arr.isArray(), "allowedDomains 必须是数组：" + data);
        arr.forEach(n -> out.add(n.asText()));
        return out;
    }

    // ---------- 权限 ----------

    @Test
    void anonymousIs401AndPlainDeveloperIs403() {
        assertEquals(401, get(null).getStatusCode().value(), "未登录必须 401");
        assertEquals(403, get(login("dev")).getStatusCode().value(),
                "普通开发人员不得读写系统级配置（权限点 system:config）");
        assertEquals(403, put(login("dev"), "{\"allowedDomains\":[\"abc-bank.com\"]}").getStatusCode().value(),
                "写接口同样要守住");
    }

    // ---------- 读 ----------

    @Test
    void getReportsSwitchKeySourceAndEffectiveNote() throws Exception {
        ResponseEntity<byte[]> resp = get(login("admin"));

        assertEquals(200, resp.getStatusCode().value(), text(resp));
        JsonNode data = json(text(resp)).path("data");
        assertEquals("app.git-identity.enforce-domain", data.path("enforceDomainKey").asText(),
                "要把配置键名给出来，运维不用翻文档");
        assertFalse(data.path("enforceDomain").asBoolean(),
                "本期待部署口径：开关默认关闭（yml 未显式打开时）");
        assertEquals("YML_DEFAULT", data.path("allowedDomainsSource").asText(),
                "库里没有行时必须如实显示来源是 yml 默认值");
        assertFalse(data.path("loadedFromDb").asBoolean());
        assertTrue(data.path("effectiveNote").asText().startsWith("当前生效："),
                "生效说明由后端给，前端不自造措辞");
        // 白名单字段是数组（不是逗号串）：前端要直接做多值输入
        assertTrue(data.path("allowedDomains").isArray(), "allowedDomains 必须是数组");
    }

    // ---------- 写：立即生效 + 来源翻转 ----------

    @Test
    void putNormalizesPersistsAndTakesEffectWithoutRestart() throws Exception {
        String token = login("admin");

        ResponseEntity<byte[]> resp = put(token, "{\"allowedDomains\":[\"@ABC-Bank.com\",\"mail.ABC-bank.com\"]}");
        assertEquals(200, resp.getStatusCode().value(), text(resp));

        JsonNode data = json(text(resp)).path("data");
        assertEquals("DB", data.path("allowedDomainsSource").asText(), "保存后来源必须变 DB");
        assertTrue(data.path("loadedFromDb").asBoolean());
        assertEquals(List.of("abc-bank.com", "mail.abc-bank.com"), domainsOf(data),
                "报文里必须是归一化后的数组（去 @、小写）");
        assertFalse(data.path("updatedAt").isNull(), "要有保存时间");
        assertFalse(data.path("updatedBy").isNull(), "要有保存人");

        // 库里真的存住了（不是只在响应里好看）
        List<String> stored = jdbcTemplate.queryForList(
                "select allowed_domains from identity_config where id = 1", String.class);
        assertEquals(1, stored.size(), "单行表必须有且只有一行");
        assertEquals("abc-bank.com,mail.abc-bank.com", stored.get(0));

        // 再次 GET：来源仍是 DB，值仍是新值（说明读的是库，不是进程里的临时变量）
        JsonNode reread = json(text(get(token))).path("data");
        assertEquals("DB", reread.path("allowedDomainsSource").asText());
        assertEquals(List.of("abc-bank.com", "mail.abc-bank.com"), domainsOf(reread));

        // 校验器这边也已经是新值：不需要重启
        assertTrue(validator.isDomainAllowed("a@mail.abc-bank.com"), "改完立即对校验生效");
    }

    /**
     * 部署实测的 500 复现：白名单拼起来 **37 字符** → 曾经撞 `stage_to VARCHAR(32)`。
     *
     * <p>为什么这条要跑真实 HTTP：这个故障不在业务逻辑里，而在「审计表列宽 × 传参位置」上——
     * 只有真的把 37 字符写进 `audit_log` 才能证明修好了（服务层用例用的是 JPA，同样能证明，
     * 但这一条还能顺带守住「接口对外不再 500」）。</p>
     */
    @Test
    void putAcceptsWhitelistLongerThan32CharsAndKeepsStageColumnsEmpty() throws Exception {
        String token = login("admin");
        String json = "{\"allowedDomains\":[\"abc-bank.com\",\"users.noreply.github.com\"]}";
        assertEquals(37, "abc-bank.com,users.noreply.github.com".length(),
                "元断言：这条用例必须真的超过 32 字符，否则复现不了本次故障");

        ResponseEntity<byte[]> resp = put(token, json);

        assertEquals(200, resp.getStatusCode().value(), text(resp));
        assertEquals(List.of("abc-bank.com", "users.noreply.github.com"),
                domainsOf(json(text(resp)).path("data")), "37 字符的白名单必须存得进去");

        Map<String, Object> audit = jdbcTemplate.queryForMap(
                "select stage_from, stage_to, detail_json from audit_log "
                        + "where action = 'IDENTITY_CONFIG_UPDATE' order by created_at desc limit 1");
        assertNull(audit.get("stage_from"), "白名单变更不是阶段流转：stage_from 必须为空");
        assertNull(audit.get("stage_to"), "stage_to 是 VARCHAR(32) 的阶段名，白名单串不许塞这里");
        String detail = String.valueOf(audit.get("detail_json"));
        assertTrue(detail.contains("users.noreply.github.com") && detail.contains("before"),
                "前后值要进 detail_json：" + detail);
    }

    @Test
    void putRejectsInvalidEntryWithTheOffendingIndex() throws Exception {
        ResponseEntity<byte[]> resp = put(login("admin"),
                "{\"allowedDomains\":[\"abc-bank.com\",\"bad entry.com\"]}");

        assertEquals(400, resp.getStatusCode().value(), text(resp));
        String body = text(resp);
        assertTrue(body.contains("第 2 项"), "400 消息必须指出第几项：" + body);
        assertFalse(jdbcTemplate.queryForList("select allowed_domains from identity_config", String.class)
                        .stream().anyMatch(s -> s.contains("bad")),
                "被拒时不得写库");
    }

    /**
     * 报文里带 {@code enforceDomain} → <b>400</b>，不许「200 但开关没变」。
     *
     * <p>这是最容易骗过评审的一条：开关本身不落库，若后端靠 Jackson 忽略未知字段，
     * 调用方会拿到 200，以为已经开启邮箱域校验。</p>
     */
    @Test
    void putRejectsSwitchChangeInsteadOfSilentlyIgnoringIt() throws Exception {
        ResponseEntity<byte[]> resp = put(login("admin"),
                "{\"allowedDomains\":[\"abc-bank.com\"],\"enforceDomain\":true}");

        assertEquals(400, resp.getStatusCode().value(), text(resp));
        String body = text(resp);
        assertTrue(body.contains("部署配置"), "要说明开关归部署配置：" + body);
        assertTrue(body.contains("app.git-identity.enforce-domain"), "要给出配置键名：" + body);
        assertTrue(jdbcTemplate.queryForList("select allowed_domains from identity_config", String.class).isEmpty(),
                "被拒时不得把白名单写进去（整单拒绝）");
    }
}
