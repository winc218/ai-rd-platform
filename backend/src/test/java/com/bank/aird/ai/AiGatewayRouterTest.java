package com.bank.aird.ai;

import com.bank.aird.ai.model.ReviewOutput;
import com.bank.aird.entity.Requirement;
import com.bank.aird.service.CoverageSample;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.DecisionEnum;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AiGatewayRouter} 的运行时路由用例（D2 的核心：切换不重启）。
 *
 * <p>也覆盖最关键的失败语义：<b>真实模式失败必须原样上抛，禁止在路由层降级成 Mock</b>（D5）。</p>
 */
class AiGatewayRouterTest {

    private final MockAiGateway mockGateway = mock(MockAiGateway.class);
    private final RealAiGateway realGateway = mock(RealAiGateway.class);
    private final AiModeService modeService = mock(AiModeService.class);
    private final AiGatewayRouter router = new AiGatewayRouter(mockGateway, realGateway, modeService);

    private final Requirement req = new Requirement();
    private final AiCallContext ctx = AiCallContext.of(
            SkillStageEnum.REQUIREMENT_REVIEW, MergedStageEnum.REQUIREMENT_REVIEW, 1001L);

    @Test
    void routesToMockWhenModeIsMock() {
        when(modeService.current()).thenReturn(AiMode.MOCK);
        ReviewOutput out = new ReviewOutput(new BigDecimal("88"), DecisionEnum.READY, 0, 0,
                List.of(), List.of(), List.of(), "ok", List.of(), List.of());
        AiResult<ReviewOutput> mockResult = AiResult.of(out, AiRunMeta.mock("mock-model", 5));
        when(mockGateway.review(any(), any())).thenReturn(mockResult);

        AiResult<ReviewOutput> r = router.review(ctx, req);

        assertSame(mockResult, r);
        assertEquals(AiMode.MOCK, router.mode());
        verify(realGateway, never()).review(any(), any());
    }

    @Test
    void routesToRealWhenModeIsReal() {
        when(modeService.current()).thenReturn(AiMode.REAL);
        ReviewOutput out = new ReviewOutput(new BigDecimal("90"), DecisionEnum.READY, 0, 0,
                List.of(), List.of(), List.of(), "real", List.of(), List.of());
        AiResult<ReviewOutput> realResult = new AiResult<>(out,
                new AiRunMeta(1L, AiMode.REAL, "deepseek-flash", "s", "1.0.0",
                        120, 100, 50, "stop", java.time.Instant.now().minusMillis(120)), false, 1);
        when(realGateway.review(any(), any())).thenReturn(realResult);

        AiResult<ReviewOutput> r = router.review(ctx, req);

        assertTrue(r.isReal(), "路由到真实后 aiMode 必须是 REAL");
        assertEquals("deepseek-flash", r.meta().modelName());
        verify(mockGateway, never()).review(any(), any());
    }

    @Test
    void realFailureIsNeverSwallowedIntoMock() {
        when(modeService.current()).thenReturn(AiMode.REAL);
        AiUnavailableException boom = new AiUnavailableException(
                AiErrorCode.AI_AUTH, "模型服务鉴权失败", false);
        when(realGateway.review(any(), any())).thenThrow(boom);

        AiUnavailableException thrown = assertThrows(AiUnavailableException.class,
                () -> router.review(ctx, req));

        assertSame(boom, thrown, "真实失败必须原样上抛，禁止降级成 Mock 产出");
        verify(mockGateway, never()).review(any(), any());
    }

    @Test
    void modeFollowsServicePerCall() {
        // 同一进程内先 MOCK 后 REAL（管理员切换配置即时生效，无需重启）
        when(modeService.current()).thenReturn(AiMode.MOCK, AiMode.REAL);
        assertEquals(AiMode.MOCK, router.mode());
        assertEquals(AiMode.REAL, router.mode());
    }

    @Test
    void specMarkdownDelegates() {
        when(modeService.current()).thenReturn(AiMode.MOCK);
        when(mockGateway.specMarkdown(any(), any())).thenReturn(
                AiResult.of("# 需规", AiRunMeta.mock("mock-model", 1)));
        assertEquals("# 需规", router.specMarkdown(ctx, req).value());
    }

    @Test
    void testReportDelegates() {
        when(modeService.current()).thenReturn(AiMode.MOCK);
        when(mockGateway.testReport(any(), any(), any(Integer.class), any(Integer.class),
                any(CoverageSample.class), any(CoverageSample.class), any(CoverageSample.class)))
                .thenReturn(AiResult.of("# 报告", AiRunMeta.mock("mock-model", 1)));
        assertEquals("# 报告", router.testReport(ctx, req, 3, 30,
                CoverageSample.of(91.0), CoverageSample.of(100.0), CoverageSample.of(100.0)).value());
    }

    @Test
    void fileResultsDelegates() {
        when(modeService.current()).thenReturn(AiMode.MOCK);
        UserStory story = new UserStory();
        when(mockGateway.fileResults(any(), any(), any(), any(), any(Integer.class), any(Boolean.class)))
                .thenReturn(AiResult.of(List.of(Map.of("path", "A.java")),
                        AiRunMeta.mock("mock-model", 1)));
        List<Map<String, Object>> files = router.fileResults(ctx, req, story,
                MergedStageEnum.CODE_GEN_REVIEW, 0, false).value();
        assertEquals("A.java", files.get(0).get("path"));
    }
}
