package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.service.RequirementService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code GET /api/v1/requirements/counts} 端点契约（需求管理页 Tab 计数）。
 *
 * <p>直接调用控制器方法验证「路由存在 + 原样透传 Service 结果」；
 * 权限口径与 {@code list} 一致（不带额外权限点），故本测试不注入任何认证上下文。
 * 数值正确性与 list 口径的一致性见 {@code RequirementCountsTest}。</p>
 */
@SpringBootTest
@Transactional
class RequirementCountsApiTest {

    @Autowired
    private RequirementController requirementController;
    @Autowired
    private RequirementService requirementService;

    /** 端点返回成功码，data 与 service.counts() 完全一致（含 doing / archived 两个键）。 */
    @Test
    void countsEndpointDelegatesToService() {
        ApiResponse<Map<String, Object>> resp = requirementController.counts();

        assertEquals(0, resp.code(), "成功响应 code 应为 0");
        assertNotNull(resp.data(), "data 不应为 null");
        assertEquals(requirementService.counts(), resp.data());
        assertTrue(resp.data().containsKey("doing"));
        assertTrue(resp.data().containsKey("archived"));
    }
}
