package com.bank.aird.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用量看板接口的权限边界与迁移落地（T01 判据 1~6、11）。
 *
 * <p><b>为什么走真实 HTTP（{@code RANDOM_PORT}）而不是 MockMvc</b>：本轮要验收的正是
 * 「Spring Security 过滤器链 + 方法级 {@code @PreAuthorize}」这条链路——MockMvc 打不到过滤器链，
 * 于是 401 与 403 的区别会在测试里消失（两者都变成"方法没进去"），
 * 而 AC5 要求的恰恰是「无权限 = 403、未登录 = 401」这两个不同的码。</p>
 *
 * <p><b>判据与断言的对应</b></p>
 * <ul>
 *   <li>判据 1：{@code flyway_schema_history} 里 version=44 且 success=true；</li>
 *   <li>判据 2：{@code menu} id=106 → {@code menu:insights / /insights / 12}；</li>
 *   <li>判据 3：{@code role_menu} menu_id=106 → role 1,2,4；</li>
 *   <li>判据 4：4 条索引存在；</li>
 *   <li>判据 5：admin 的菜单树含 {@code /insights}，dev 不含；</li>
 *   <li>判据 6：dev 直接请求 {@code /summary} → 403；</li>
 *   <li>判据 11：匿名请求 {@code /status} → 401（不能让匿名探测到配置）。</li>
 * </ul>
 *
 * <p><b>造数纪律（本类也给下一个加用例的人看）</b>：测试库是
 * {@code jdbc:h2:mem:aird;...;DB_CLOSE_DELAY=-1}（{@code application-test.yml}），
 * 同 JVM 内所有 {@code @SpringBootTest} <b>共享同一个库</b>，而 {@code DataInitializer}
 * 没有 {@code @Profile}/{@code @ConditionalOn}（唯一跳过条件是
 * {@code if (userRepository.count() > 0) return;}）——<b>任何集成测试拿到的都是"被种子填满的库"，
 * 空基线造不出来</b>。</p>
 *
 * <p>所以本类这 4 条碰 V44 表的断言（flyway 历史 / menu 106 / role_menu / 四个索引）全部
 * <b>按主键或按版本号精确查找</b>（{@code where version='44'}、{@code where id=106}），
 * 没有一条写"全库只有 N 行"。以后加用例请照这个形状写：
 * <b>空的不是数据库，是断言的范围</b>。写成"全库计数"的断言会单跑绿、全量跑红，
 * 而且红的时候完全指错方向（看起来像自己的代码坏了）。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class InsightsApiPermissionTest {

    private static final String STATUS_URL = "/api/v1/insights/status";
    private static final String SUMMARY_URL = "/api/v1/insights/summary";
    private static final String PATROL_URL = "/api/v1/insights/patrol";
    private static final String SELF_CHECK_URL = "/api/v1/insights/self-check";
    private static final String LOGIN_URL = "/api/v1/auth/login";
    private static final String PERMISSIONS_URL = "/api/v1/auth/permissions";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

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

    /** 带 token 发 GET。 */
    private ResponseEntity<String> get(String url, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    // ---------------- 判据 1~4：迁移真的落到了库里 ----------------

    @Test
    @DisplayName("判据1：flyway_schema_history 里 version=44 且 success=true")
    void migrationV44Applied() {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "select version, success from flyway_schema_history where version = '44'");
        assertEquals(1, rows.size(), "V44 应恰好有一条历史记录，实为 " + rows);
        Object success = rows.get(0).get("success");
        assertTrue(Boolean.TRUE.equals(success) || "TRUE".equalsIgnoreCase(String.valueOf(success)),
                "V44 的 success 应为 true，实为 " + success);
    }

    @Test
    @DisplayName("判据2：menu id=106 → menu:insights / /insights / sort=12")
    void menuRowInserted() {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "select permission_code, path, sort, name, visible from menu where id = 106");
        assertEquals("menu:insights", String.valueOf(row.get("permission_code")));
        assertEquals("/insights", String.valueOf(row.get("path")));
        assertEquals(12, ((Number) row.get("sort")).intValue());
        assertEquals("用量看板", String.valueOf(row.get("name")));
        assertTrue(Boolean.TRUE.equals(row.get("visible"))
                        || "TRUE".equalsIgnoreCase(String.valueOf(row.get("visible"))),
                "菜单必须 visible=true，否则所有角色都看不到它");
    }

    @Test
    @DisplayName("判据3：role_menu menu_id=106 → role 1,2,4（开发人员 3 / 业务提出人 5 不授）")
    void roleMenuGrantedToThreeRoles() {
        List<Long> roleIds = jdbcTemplate.queryForList(
                "select role_id from role_menu where menu_id = 106 order by role_id", Long.class);
        assertEquals(List.of(1L, 2L, 4L), roleIds,
                "看板只授平台管理员/需求管理员/QA；多授一个角色等于把全量运营数据扩大开放面");
    }

    @Test
    @DisplayName("判据4：V44 的 4 条只读查询索引全部存在")
    void fourIndexesExist() {
        List<String> names = List.of("idx_sel_started", "idx_sa_stage_time",
                "idx_sa_escalation_time", "idx_cgt_claim_wait");
        for (String name : names) {
            Integer count = jdbcTemplate.queryForObject(
                    "select count(*) from information_schema.indexes where lower(index_name) = ?",
                    Integer.class, name);
            assertNotNull(count);
            assertEquals(1, count.intValue(), "索引 " + name + " 未建（V44 ③ 段）");
        }
    }

    // ---------------- 判据 5：菜单树按角色下发 ----------------

    @Test
    @DisplayName("判据5：admin 的菜单树含 /insights，dev 的菜单树不含")
    void menuTreeDiffersByRole() throws Exception {
        assertTrue(menuPaths(login("admin")).contains("/insights"),
                "平台管理员应能在左侧看到「用量看板」");
        assertFalse(menuPaths(login("dev")).contains("/insights"),
                "开发人员不该看到全局看板（PRD §4.1 明确不面向）");
    }

    /** 取该用户菜单树里的全部 path（递归展平）。 */
    private List<String> menuPaths(String token) throws Exception {
        ResponseEntity<String> resp = get(PERMISSIONS_URL, token);
        assertEquals(200, resp.getStatusCode().value());
        JsonNode root = objectMapper.readTree(resp.getBody());
        return collectPaths(root.path("data").path("menus"));
    }

    private List<String> collectPaths(JsonNode nodes) {
        List<String> out = new java.util.ArrayList<>();
        for (JsonNode node : nodes) {
            String path = node.path("path").asText(null);
            if (path != null && !path.isBlank()) {
                out.add(path);
            }
            out.addAll(collectPaths(node.path("children")));
        }
        return out;
    }

    // ---------------- 判据 6 / 11：权限链 ----------------

    @Test
    @DisplayName("判据11：匿名访问 /insights/status → 401（不能让匿名探测到配置）")
    void anonymousGets401() {
        assertEquals(401, get(STATUS_URL, null).getStatusCode().value());
    }

    @Test
    @DisplayName("判据6：dev 访问 /insights/summary → 403，body code=403 且 data=null")
    void developerGets403OnSummary() throws Exception {
        ResponseEntity<String> resp = get(SUMMARY_URL, login("dev"));
        assertEquals(403, resp.getStatusCode().value(), "无 menu:insights 权限应为 403（AC5）");
        JsonNode root = objectMapper.readTree(resp.getBody());
        assertEquals(403, root.path("code").asInt());
        assertTrue(root.path("data").isNull(), "403 响应体不得携带任何统计数据");
    }

    @Test
    @DisplayName("dev 访问 /insights/patrol 与 /self-check 同样是 403（三个业务方法同一权限点）")
    void developerGets403OnAllBusinessEndpoints() {
        String token = login("dev");
        assertEquals(403, get(PATROL_URL, token).getStatusCode().value());
        assertEquals(403, get(SELF_CHECK_URL, token).getStatusCode().value());
    }

    @Test
    @DisplayName("/status 不检查开关也不泄露统计：admin 拿到 200 + 仅一个布尔字段")
    void statusReturnsOnlyEnabledFlag() throws Exception {
        ResponseEntity<String> resp = get(STATUS_URL, login("admin"));
        assertEquals(200, resp.getStatusCode().value());
        JsonNode root = objectMapper.readTree(resp.getBody());
        assertEquals(0, root.path("code").asInt());
        JsonNode data = root.path("data");
        assertTrue(data.path("enabled").asBoolean(true), "默认配置下 enabled 应为 true");
        assertEquals(1, data.size(), "探针只能返回 enabled 一个字段，多一个就是泄密面，实为 " + data);
    }

    @Test
    @DisplayName("admin：summary / patrol / self-check 均为 200")
    void adminGets200OnAllEndpoints() throws Exception {
        String token = login("admin");
        assertEquals(200, get(SUMMARY_URL, token).getStatusCode().value());
        assertEquals(200, get(PATROL_URL, token).getStatusCode().value());
        assertEquals(200, get(SELF_CHECK_URL, token).getStatusCode().value());
        // T03 已接入四区聚合：summary 现在返回真实 data（T01 时它是 null 骨架，
        // 那条断言已在 T03 提交里改成"data 非空且 window.windowDays 存在"）。
        JsonNode root = objectMapper.readTree(get(SUMMARY_URL, token).getBody());
        assertEquals(0, root.path("code").asInt());
        assertFalse(root.path("data").isNull(), "T03 之后 summary 必须返回四区数据");
        assertTrue(root.path("data").path("window").path("windowDays").asInt(0) > 0,
                "缺省窗口天数必须由服务端归一后返回，前端不硬编码");
    }

    @Test
    @DisplayName("非法入参一律 400，且文案与设计 §2.1 逐字一致")
    void illegalParamsGet400() throws Exception {
        String token = login("admin");

        ResponseEntity<String> windowDays = get(SUMMARY_URL + "?windowDays=15", token);
        assertEquals(400, windowDays.getStatusCode().value());
        assertTrue(windowDays.getBody().contains("windowDays 仅支持 7 / 30 / 90"),
                "实际响应：" + windowDays.getBody());

        ResponseEntity<String> stage = get(SUMMARY_URL + "?stage=NOT_A_STAGE", token);
        assertEquals(400, stage.getStatusCode().value());
        assertTrue(stage.getBody().contains("非法阶段：NOT_A_STAGE"), "实际响应：" + stage.getBody());

        ResponseEntity<String> skillStage = get(SUMMARY_URL + "?skillStage=NOT_A_SKILL", token);
        assertEquals(400, skillStage.getStatusCode().value());
        assertTrue(skillStage.getBody().contains("非法 Skill 阶段：NOT_A_SKILL"),
                "实际响应：" + skillStage.getBody());

        ResponseEntity<String> aiMode = get(SUMMARY_URL + "?aiMode=FAKE", token);
        assertEquals(400, aiMode.getStatusCode().value());
        assertTrue(aiMode.getBody().contains("aiMode 仅支持 REAL / MOCK / UNKNOWN"),
                "实际响应：" + aiMode.getBody());
    }
}
