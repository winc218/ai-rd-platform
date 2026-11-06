package com.bank.aird.service.identity;

import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.service.codegen.CommitMessageMetaBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * commit message Trailer 构造与 07 §17 / PRD §4L.2 字段一致性（8 字段，顺序一致）。
 *
 * <p>纯单元测试：使用 {@link CommitMessageMetaBuilder} 不依赖仓库的重载。</p>
 */
class CommitMessageTrailerTest {

    private final CommitMessageMetaBuilder builder = new CommitMessageMetaBuilder(null);

    @Test
    void trailersMatchSpecificationOrderAndFields() {
        CommitMessageMetaBuilder.SkillMeta skill =
                new CommitMessageMetaBuilder.SkillMeta("code_generate", "1.0.0", "gpt-x");
        CommitMessageMetaBuilder.CommitIdentity identity =
                new CommitMessageMetaBuilder.CommitIdentity("张三", "zhang.san@abc-bank.com", null, null);

        List<String> trailers = builder.trailers("REQ-PLAN-001", CodeGenMode.PLATFORM, skill, identity);

        assertEquals(8, trailers.size(), "固定 8 个 Trailer 字段（§17.1）");
        assertEquals("Generated-By: AI-PLATFORM", trailers.get(0));
        assertEquals("Skill-Name: code_generate", trailers.get(1));
        assertEquals("Skill-Version: 1.0.0", trailers.get(2));
        assertEquals("Requirement: REQ-PLAN-001", trailers.get(3));
        assertEquals("Stage: ⑤-code-generation", trailers.get(4));
        assertEquals("Model: gpt-x", trailers.get(5));
        assertEquals("Reviewed-by: ", trailers.get(6));
        assertEquals("Co-authored-by: 张三<zhang.san@abc-bank.com>", trailers.get(7));
    }

    @Test
    void localModeUsesLocalAgentGeneratedBy() {
        List<String> trailers = builder.trailers("REQ-PLAN-002", CodeGenMode.LOCAL,
                new CommitMessageMetaBuilder.SkillMeta("code_generate", "1.0.0", "gpt-x"),
                new CommitMessageMetaBuilder.CommitIdentity("李四", "lisi@abc-bank.com", null, null));
        assertEquals("Generated-By: AI-LOCAL-AGENT", trailers.get(0));
    }

    @Test
    void reviewerBackfilledAfterClaim() {
        List<String> trailers = builder.trailers("REQ-PLAN-003", CodeGenMode.PLATFORM,
                new CommitMessageMetaBuilder.SkillMeta("code_generate", "1.0.0", "gpt-x"),
                new CommitMessageMetaBuilder.CommitIdentity("张三", "zhang.san@abc-bank.com",
                        "张三", "zhang.san@abc-bank.com"));
        assertEquals("Reviewed-by: 张三<zhang.san@abc-bank.com>", trailers.get(6));
    }

    @Test
    void fullMessageContainsTitleAndAllTrailers() {
        CommitMessageMetaBuilder.SkillMeta skill =
                new CommitMessageMetaBuilder.SkillMeta("code_generate", "1.0.0", "gpt-x");
        CommitMessageMetaBuilder.CommitIdentity identity =
                new CommitMessageMetaBuilder.CommitIdentity("张三", "zhang.san@abc-bank.com", null, null);
        String msg = builder.build("订单支付优化", "REQ-PLAN-001", CodeGenMode.PLATFORM, skill, identity,
                "本次变更一句话说明");
        assertTrue(msg.contains("订单支付优化（REQ-PLAN-001 ⑤代码生成）"));
        assertTrue(msg.contains("本次变更一句话说明"));
        for (String t : builder.trailers("REQ-PLAN-001", CodeGenMode.PLATFORM, skill, identity)) {
            assertTrue(msg.contains(t), "完整 message 应包含 Trailer：" + t);
        }
    }
}
