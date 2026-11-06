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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 数据维护接口的权限边界（真实 HTTP 链路，覆盖 Spring Security 过滤器链 + 方法级 @PreAuthorize）。
 *
 * <p>验收口径：<b>无 token → 401</b>；<b>普通开发人员（dev）→ 403</b>；
 * <b>平台管理员（admin）→ 200 且返回 5 个域</b>。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DataPurgeControllerTest {

    private static final String SCOPE_URL = "/api/v1/system/data-purge/scope";
    private static final String LOGIN_URL = "/api/v1/auth/login";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private TestRestTemplate restTemplate;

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

    /** 带 token 请求 scope。 */
    private ResponseEntity<String> getScope(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.exchange(SCOPE_URL, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    @Test
    @DisplayName("无 token 访问 scope → 401")
    void noTokenReturns401() {
        assertEquals(401, getScope(null).getStatusCode().value());
    }

    @Test
    @DisplayName("普通开发人员 dev 访问 scope → 403")
    void developerReturns403() {
        assertEquals(403, getScope(login("dev")).getStatusCode().value());
    }

    @Test
    @DisplayName("平台管理员 admin 访问 scope → 200 且返回 5 个域、行数非全 0")
    void adminReturns200WithFiveDomains() throws Exception {
        ResponseEntity<String> resp = getScope(login("admin"));
        assertEquals(200, resp.getStatusCode().value());

        JsonNode root = objectMapper.readTree(resp.getBody());
        assertEquals(0, root.path("code").asInt(), "业务响应码应为 0");
        JsonNode domains = root.path("data").path("domains");
        assertEquals(5, domains.size(), "应返回 5 个清理域");

        long totalRows = root.path("data").path("totalRows").asLong();
        assertTrue(totalRows > 0, "总行数不应为 0（演示库有数据）");

        boolean hasRequirement = false;
        for (JsonNode domain : domains) {
            if ("REQUIREMENT".equals(domain.path("code").asText())) {
                hasRequirement = true;
                assertTrue(domain.path("totalRows").asLong() > 0, "REQUIREMENT 域行数应大于 0");
            }
        }
        assertTrue(hasRequirement, "应包含 REQUIREMENT 域");
    }
}
