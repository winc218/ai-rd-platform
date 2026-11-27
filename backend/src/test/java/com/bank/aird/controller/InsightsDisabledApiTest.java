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

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code app.insights.enabled=false} 下的行为（T01 判据 7、10）。
 *
 * <p><b>为什么用 {@code @SpringBootTest(properties=...)} 而不是真的重启进程</b>：
 * 判据原文是"重启后 404"。重启 8080 上的实例会抽掉别人的运行环境（见设计 §11.2），
 * 而这条判据要验的只是「开关为 false 时装配出来的容器给出什么响应」——
 * 用一个独立上下文即可，语义完全等价，代价小两个数量级。</p>
 *
 * <p>这个类会与 {@link InsightsApiPermissionTest} 使用<b>不同的</b> Spring 上下文
 * （properties 不同 → 缓存键不同 → 新起一个）。这是刻意接受的成本：
 * 合并成一个类就只能验一侧。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.insights.enabled=false")
class InsightsDisabledApiTest {

    private static final String STATUS_URL = "/api/v1/insights/status";
    private static final String SUMMARY_URL = "/api/v1/insights/summary";
    private static final String PATROL_URL = "/api/v1/insights/patrol";
    private static final String SELF_CHECK_URL = "/api/v1/insights/self-check";
    private static final String LOGIN_URL = "/api/v1/auth/login";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private TestRestTemplate restTemplate;

    private String login(String username) {
        ResponseEntity<Map> resp = restTemplate.postForEntity(LOGIN_URL,
                Map.of("username", username, "password", "123456"), Map.class);
        assertEquals(200, resp.getStatusCode().value(), "登录失败：" + username);
        Map<?, ?> data = (Map<?, ?>) resp.getBody().get("data");
        assertNotNull(data);
        return (String) data.get("token");
    }

    private ResponseEntity<String> get(String url, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    @Test
    @DisplayName("判据10：enabled=false 时 /status 仍 200 且 data.enabled==false（前端唯一的信息来源）")
    void statusStillReachableAndReportsDisabled() throws Exception {
        ResponseEntity<String> resp = get(STATUS_URL, login("admin"));
        assertEquals(200, resp.getStatusCode().value(),
                "探针必须不受开关约束，否则前端永远拿不到 false，菜单就永远标不出「（已关闭）」");
        JsonNode root = objectMapper.readTree(resp.getBody());
        assertFalse(root.path("data").path("enabled").asBoolean(true),
                "enabled 应为 false，实际响应：" + resp.getBody());
    }

    @Test
    @DisplayName("判据7：enabled=false 时 /summary → 404（不是 403、不是 500）")
    void summaryReturns404WhenDisabled() throws Exception {
        ResponseEntity<String> resp = get(SUMMARY_URL, login("admin"));
        assertEquals(404, resp.getStatusCode().value(),
                "关闭态必须是 404：前端据此渲染「已在配置中关闭」屏而不是通用错误");
        JsonNode root = objectMapper.readTree(resp.getBody());
        assertEquals(404, root.path("code").asInt());
        assertTrue(root.path("message").asText("").contains("app.insights.enabled=false"),
                "404 文案必须指名配置键，否则用户无法自救；实际：" + root.path("message").asText());
    }

    @Test
    @DisplayName("enabled=false 时 patrol / self-check 同样 404（三个业务方法同一条开关判定）")
    void allBusinessEndpointsReturn404WhenDisabled() {
        String token = login("admin");
        assertEquals(404, get(PATROL_URL, token).getStatusCode().value());
        assertEquals(404, get(SELF_CHECK_URL, token).getStatusCode().value());
    }

    @Test
    @DisplayName("关闭态下权限仍然先于开关：dev 拿 403 而不是 404（不能靠码差探测配置）")
    void permissionStillWinsOverSwitch() {
        assertEquals(403, get(SUMMARY_URL, login("dev")).getStatusCode().value(),
                "若这里返回 404，说明安全链在开关之后，无权限用户可据此探测部署配置");
    }
}
