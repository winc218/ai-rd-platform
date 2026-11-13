package com.bank.aird.ai;

import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.service.GenerationContext;
import com.bank.aird.service.MockAiService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Mock 网关的<b>行为逐字不变</b>回归（门面包装的最关键约束）。
 *
 * <p>这条用例的由来是一次真实回归：{@code MockAiGateway.specMarkdown} 第一版只调了单参
 * {@code generateSpecMarkdown(req)}，把打回意见丢了 → 需规正文不再追加「本次修订说明」章节
 * → {@code StageRejectServiceTest.regenerateBumpsSpecVersionAndWritesTask} 变红。
 * 门面包装的唯一职责就是"行为不变"，所以这里显式钉住。</p>
 */
class MockAiGatewayTest {

    private final MockAiGateway gateway = new MockAiGateway(new MockAiService(), null);

    private static Requirement req() {
        Requirement r = new Requirement();
        r.setId(1001L);
        r.setCode("REQ-TEST-001");
        r.setTitle("支付流程优化需求");
        r.setContentText("需要支持线上支付。");
        return r;
    }

    @Test
    void specWithoutRejectReasonHasNoRevisionSection() {
        AiCallContext ctx = AiCallContext.of(SkillStageEnum.SPEC_GENERATE,
                MergedStageEnum.SPEC_GENERATE, 1001L);
        String md = gateway.specMarkdown(ctx, req()).value();
        assertTrue(!md.contains("本次修订说明"), "首次生成不应有修订说明章节");
    }

    @Test
    void specWithRejectReasonAppendsRevisionSection() {
        AiCallContext ctx = new AiCallContext(SkillStageEnum.SPEC_GENERATE,
                MergedStageEnum.SPEC_GENERATE, 1001L, "缺少异常流程说明", 1, 2002L);
        String md = gateway.specMarkdown(ctx, req()).value();
        assertTrue(md.contains("本次修订说明"), "带打回意见必须追加修订说明章节（v1.1 行为）");
        assertTrue(md.contains("缺少异常流程说明"), "修订说明要包含打回原因原文");
    }

    @Test
    void specRejectReasonSurvivesGenerationContextRoundTrip() {
        // 与 SpecDocService 的实际构造方式一致：GenerationContext.reason() → AiCallContext.rejectReason()
        GenerationContext genCtx = new GenerationContext(1001L, MergedStageEnum.SPEC_GENERATE,
                2002L, "验收标准不可量化", 2, 3, null);
        AiCallContext aiCtx = new AiCallContext(SkillStageEnum.SPEC_GENERATE,
                MergedStageEnum.SPEC_GENERATE, genCtx.requirementId(), genCtx.reason(),
                genCtx.rejectSeq(), genCtx.generationTaskId());

        String md = gateway.specMarkdown(aiCtx, req()).value();
        assertTrue(md.contains("本次修订说明"));
        assertTrue(md.contains("验收标准不可量化"));
        assertTrue(md.contains("第 2 次"), "打回序号要如实带入");
    }
}
