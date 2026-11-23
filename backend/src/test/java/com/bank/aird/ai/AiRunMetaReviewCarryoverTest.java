package com.bank.aird.ai;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * {@link AiRunMeta#withReview} 重建元数据时<b>必须保住 {@code modelConfigId}</b>。
 *
 * <p>这条为什么单独写：④（特性故事 + 评审）那一路是
 * {@code genOut.meta(genRunId).withReview(revRunId, revOut.response)}——<b>重新 new 一个 record</b>。
 * record 的每个分量都要显式传一遍，漏一个就静默变成 null，而且失败得极其安静：
 * 行照常落库、状态照常 SUCCESS，只是「这次用的是哪条配置」没了，页面上完全看不出来。</p>
 *
 * <p>契约测试 {@code RealAiGatewayModelConfigIdWiringTest} 只有 {@code review()} 一条成功路径，
 * 那条不走 {@code withReview}，所以它覆盖不到这里——这是本类存在的唯一理由。</p>
 */
class AiRunMetaReviewCarryoverTest {

    private static final long CONFIG_ID = 9001L;

    @Test
    @DisplayName("withReview 重建 meta 时 modelConfigId 不许丢（④ 会重建一次）")
    void withReviewKeepsModelConfigId() {
        AiRunMeta original = new AiRunMeta(null, AiMode.REAL, "deepseek-flash", "code_generate", "3.2.0",
                120L, 100, 50, "stop", Instant.now(), CONFIG_ID);
        AiResponse review = new AiResponse("{}", 10, 5, "stop", "resp-2", "deepseek-flash", 200,
                60L, Instant.now(), null);

        AiRunMeta rebuilt = original.withReview(777L, review);

        assertEquals(Long.valueOf(CONFIG_ID), rebuilt.modelConfigId(),
                "withReview 重建后配置 id 变成 null —— ④ 的留痕就再也答不出「用的是哪条配置」");
        // 顺带钉住这个方法的其它语义，防止将来「修一个丢一个」。
        //
        // 这里**不断言 runId**：现状是 {@code withReview} 不收 {@code reviewRunId}（它保留原 runId，
        // 评审侧的 id 由调用方写进 exec_result_json 的 summary.reviewRunId）。这个形参目前没被读，
        // 属既有问题、不在本次范围；写一条断言把它钉成「正确」反而会和 javadoc 打架。
        assertEquals(Integer.valueOf(110), rebuilt.promptTokens(), "两边 token 应累加");
        assertEquals(Integer.valueOf(55), rebuilt.completionTokens(), "两边 token 应累加");
        assertNotNull(rebuilt.startedAt(), "开始时刻应保留原调用的");
    }
}
