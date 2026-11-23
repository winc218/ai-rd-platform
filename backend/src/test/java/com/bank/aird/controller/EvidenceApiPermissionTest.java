package com.bank.aird.controller;

import com.bank.aird.repository.RequirementRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 证据端点的权限边界（真实 HTTP：Spring Security 过滤器链 + 控制器里的显式鉴权）。
 *
 * <p><b>为什么「读」和「导」要各测一条</b>：这两件事的责任人不同。开发人员必须能看到自己
 * ⑤⑥⑦ 的证据等级（否则只会去群里问），但导出件会离开系统、成为投产/审计材料，
 * 所以「读 200」与「导 403」必须同时成立——只测一边，另一边被顺手打开时没人知道。</p>
 *
 * <p><b>为什么 403 要断言消息内容</b>：这条 403 是本端点唯一的解释机会。
 * 只说「无权限」，用户会以为是配置漏了权限点，然后去找管理员要；而真实原因是
 * 「导出件会离开系统」——这是权限设计，不是漏配。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EvidenceApiPermissionTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private RequirementRepository requirementRepository;

    private Long requirementId() {
        return requirementRepository.findAll().stream()
                .findFirst()
                .map(r -> r.getId())
                .orElseThrow(() -> new IllegalStateException("种子数据里没有需求，无法构造请求"));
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

    private ResponseEntity<byte[]> get(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        // 用 byte[] 收：String 转换器在没有 charset 参数时按 ISO-8859-1 解，中文消息会糊掉，
        // 而下面的断言正是要读中文原文。
        return restTemplate.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
    }

    private String body(ResponseEntity<byte[]> resp) {
        return new String(resp.getBody() == null ? new byte[0] : resp.getBody(), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("开发人员：GET .../evidence → 200（看得到等级），GET .../evidence/export → 403")
    void developerCanReadButCannotExport() {
        String token = login("dev");
        Long id = requirementId();

        ResponseEntity<byte[]> read = get("/api/v1/requirements/" + id + "/evidence", token);
        assertEquals(200, read.getStatusCode().value(), "开发人员必须能看到自己 ⑤⑥⑦ 的证据等级");

        ResponseEntity<byte[]> export = get("/api/v1/requirements/" + id + "/evidence/export?format=csv", token);
        assertEquals(403, export.getStatusCode().value(), "开发人员不该能导出（导出件会离开系统）");
        String message = body(export);
        assertTrue(message.contains("导出件会离开系统"),
                "403 必须说明后果，否则会被当成「漏配权限点」去找管理员：" + message);
        assertTrue(message.contains("evidence:export"), "要写出缺的是哪个权限点：" + message);
    }

    @Test
    @DisplayName("QA / 需求管理员：导出 200，且拿到的是带 BOM 的 CSV 附件")
    void qaAndRequirementAdminCanExport() {
        Long id = requirementId();
        for (String username : new String[]{"qa", "reqm"}) {
            String token = login(username);
            ResponseEntity<byte[]> export = get(
                    "/api/v1/requirements/" + id + "/evidence/export?format=csv", token);
            assertEquals(200, export.getStatusCode().value(), username + " 应能导出");
            String disposition = export.getHeaders().getFirst("Content-Disposition");
            assertNotNull(disposition, username + " 的响应缺少附件头");
            assertTrue(disposition.contains("attachment"), disposition);
            String csv = body(export);
            assertTrue(csv.startsWith("\uFEFF"), "CSV 必须带 BOM（Excel 双击不乱码）");
            assertTrue(csv.contains("证据等级"), "首行表头缺「证据等级」");
            assertTrue(csv.contains("身份锚"), "首行表头缺「身份锚」");
            assertTrue(csv.contains("祖先关系"), "V41 起表头必须有「祖先关系」");
        }
    }
}
