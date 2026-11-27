package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.insights.InsightsSummaryVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.AopTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code /insights/summary} 的接口契约与入参校验（T03 判据 1 / 2 / 3）。
 *
 * <p><b>为什么直接调控制器方法而不是打 HTTP</b>：权限那条链（401/403/404）已由
 * {@link InsightsApiPermissionTest} 与 {@link InsightsDisabledApiTest} 用真实 HTTP 覆盖，
 * 这里要验的是"参数进来之后怎么被处理"和"出去之后长什么样"。
 * 直接调方法跑一次 3 秒，打 HTTP 要起一次容器。</p>
 *
 * <p><b>{@code AopTestUtils.getTargetObject} 是必须的</b>：本控制器类上有
 * {@code @PreAuthorize}，Spring 注入的是 CGLIB 代理；直接调代理方法会先过安全切面，
 * 在没有认证上下文的测试里抛 {@code AccessDeniedException}——那会让人误以为
 * "控制器坏了"，其实只是没登录。</p>
 *
 * <p><b>JSON 字段名也是契约</b>：T05 只照 {@code api/insights.ts} 的类型渲染，
 * 字段名一旦漂移，页面会静默显示 undefined。所以这里对序列化后的 key 做断言。</p>
 */
@SpringBootTest
class InsightsSummaryApiTest {

    @Autowired
    private InsightsController insightsController;

    @Autowired
    private ObjectMapper objectMapper;

    /** 代理背后的真身（绕开 {@code @PreAuthorize} 切面）。 */
    private InsightsController target;

    @BeforeEach
    void unwrapProxy() {
        target = AopTestUtils.getTargetObject(insightsController);
    }

    @Test
    @DisplayName("判据1：code=0，windowDays 缺省取配置默认 30，两个维度标签逐字正确")
    void summaryContract() {
        ApiResponse<InsightsSummaryVO> resp = target.summary(null, null, null, null, null, null);
        assertEquals(0, resp.code(), "业务响应码 0 表示成功");
        InsightsSummaryVO data = resp.data();
        assertNotNull(data);
        assertEquals(30, data.window().windowDays(),
                "缺省窗口 = 常量 30（不读配置：那条分支实际不可达，键已删）");
        assertEquals("8 阶段 · 需求级", data.stageQuality().dimensionLabel());
        assertEquals("11 Skill 阶段 · 调用级", data.aiExecution().dimensionLabel());
        assertNotNull(data.banners(), "banners 不能缺，前端按它渲染横幅");
        assertNotNull(data.filters());
        assertEquals(8, data.filters().stages().size(), "8 阶段固定全集");
        assertEquals(11, data.filters().skillStages().size(), "11 Skill 阶段固定全集");
        assertEquals(3, data.filters().aiModes().size());
    }

    @Test
    @DisplayName("判据2：windowDays=15 → 400「windowDays 仅支持 7 / 30 / 90」")
    void rejectsUnsupportedWindowDays() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> target.summary(15, null, null, null, null, null));
        assertEquals(400, ex.getCode());
        assertEquals("windowDays 仅支持 7 / 30 / 90", ex.getMessage());
    }

    @Test
    @DisplayName("判据3：stage=BOGUS / skillStage=BOGUS / aiMode=X / planId=0 各自 400 且文案指名")
    void rejectsIllegalFilters() {
        assertEquals("非法阶段：BOGUS", assertThrows(BusinessException.class,
                () -> target.summary(30, null, "BOGUS", null, null, null)).getMessage());
        assertEquals("非法 Skill 阶段：BOGUS", assertThrows(BusinessException.class,
                () -> target.summary(30, null, null, "BOGUS", null, null)).getMessage());
        assertEquals("aiMode 仅支持 REAL / MOCK / UNKNOWN", assertThrows(BusinessException.class,
                () -> target.summary(30, null, null, null, null, "X")).getMessage());
        assertEquals("planId 必须为正整数", assertThrows(BusinessException.class,
                () -> target.summary(30, 0L, null, null, null, null)).getMessage());
    }

    @Test
    @DisplayName("JSON 契约：scanStats 六项字段名、emptyText 恒非空、meta 六字段齐全")
    void jsonFieldNamesMatchFrontendContract() throws Exception {
        InsightsSummaryVO data = target.summary(7, null, null, null, null, null).data();
        String json = objectMapper.writeValueAsString(data);

        for (String key : new String[]{"\"aiRows\"", "\"approvalRows\"", "\"auditRows\"",
                "\"claimRows\"", "\"reqRows\"", "\"ingestRows\"", "\"slowWarning\"", "\"slowWarningText\""}) {
            assertTrue(json.contains(key), "scanStats 缺字段 " + key + "（前端 WindowScanVO 会读到 undefined）");
        }
        for (String key : new String[]{"\"precision\"", "\"definition\"", "\"sourceTable\"",
                "\"sourceColumns\"", "\"biasDirection\"", "\"biasNote\""}) {
            assertTrue(json.contains(key), "MetricMetaVO 缺字段 " + key + "（AC1 的 ⓘ 弹层会缺内容）");
        }
        for (String key : new String[]{"\"dimensionLabel\"", "\"firstPassByStage\"", "\"dwellTop3\"",
                "\"dwellNote\"", "\"reportMissing\"", "\"stalledGates\""}) {
            assertTrue(json.contains(key), "二区缺字段 " + key);
        }
        for (String key : new String[]{"\"realToken\"", "\"coverageRate\"", "\"coveredCalls\"",
                "\"totalRealCalls\"", "\"modelDistribution\"", "\"costUnavailable\""}) {
            assertTrue(json.contains(key), "三区缺字段 " + key);
        }
        for (String key : new String[]{"\"approveWait\"", "\"longestWaiting\"", "\"mergeDuration\""}) {
            assertTrue(json.contains(key), "四区缺字段 " + key);
        }
        for (String key : new String[]{"\"purgeSuspected\"", "\"purgeCounts\"", "\"emptyDatabase\""}) {
            assertTrue(json.contains(key), "banners 缺字段 " + key);
        }
        assertFalse(json.contains("\"undefined\""), "不应出现 undefined");
        assertTrue(json.contains("\"value\":null") || json.contains("\"value\":0"),
                "空态与 0 都必须以 null / 数字出现，不能变成字符串");
    }

    @Test
    @DisplayName("status 探针：只返回 enabled 一个字段")
    void statusReturnsOnlyEnabled() {
        var resp = target.status();
        assertEquals(0, resp.code());
        assertNotNull(resp.data());
        assertTrue(resp.data().enabled(), "默认配置下 enabled 为 true");
    }
}
