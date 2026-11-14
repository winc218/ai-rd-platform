package com.bank.aird.ai;

import com.bank.aird.enums.SkillStageEnum;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 内置 Schema 与 SKILL 契约的对齐护栏。
 *
 * <p><b>为什么需要这组断言</b>：{@link AiOutputSchemas#of} 的唯一消费方是
 * {@code PromptAssembler}，它把 schema 拼进 system prompt——也就是说 schema 是<b>给模型看的指令</b>。
 * 卡点 A 的成因就是 schema 与 SKILL.md 在同一条 prompt 里给出互相矛盾的字段名
 * （schema 要 {@code path/passed}，SKILL 要 {@code fileName/overallPassed}）。
 * 这组测试把对齐结果钉住：以后谁改回旧字段名，测试立刻红，而不是等到真实跑一轮才发现
 * 「评审永远不通过」这种静默故障。</p>
 */
class AiOutputSchemasContractTest {

    @Test
    @DisplayName("⑤⑥⑦ 生成类 schema 以 SKILL 的 fileName 为主字段，path 仅作兼容别名")
    void fileResultsSchemaUsesSkillFileNames() {
        String schema = AiOutputSchemas.of(SkillStageEnum.CODE_GENERATE);
        assertNotNull(schema);
        assertTrue(schema.contains("\"fileName\""), "必须声明 fileName（SKILL 契约字段）");
        assertTrue(schema.contains("\"path\""), "path 保留为兼容别名，便于旧输出继续被接受");
        assertTrue(schema.contains("\"changeType\""), "SKILL 要求的 changeType 必须出现在 schema 里");
        assertTrue(schema.contains("\"storyRefs\""), "SKILL 要求的 storyRefs 必须出现在 schema 里");
        assertTrue(schema.contains("\"taskRefs\""), "SKILL 要求的 taskRefs 必须出现在 schema 里");
        assertFalse(schema.contains("\"required\":[\"path\",\"content\"]"),
                "不能把 required 写成旧形态，否则又回到两套字段名打架");
    }

    @Test
    @DisplayName("⑥ 评审 schema 以 overallPassed 为主结论字段，passed 保留为兼容别名")
    void reviewSchemaUsesSkillVerdictField() {
        String schema = AiOutputSchemas.of(SkillStageEnum.CODE_REVIEW);
        assertNotNull(schema);
        assertTrue(schema.contains("\"overallPassed\""), "必须声明 overallPassed（SKILL 契约字段）");
        assertTrue(schema.contains("\"passed\""), "passed 保留为兼容别名");
        assertFalse(schema.contains("\"required\":[\"passed\""),
                "required 不能再以 passed 打头，否则模型照 SKILL 输出时会缺 required 字段");
    }

    @Test
    @DisplayName("③ 需规评审 decision 必须有 enum，且值只能是 SKILL 的 PASS/CONDITIONAL_PASS/REJECT")
    void specReviewDecisionHasSkillEnum() {
        String schema = AiOutputSchemas.of(SkillStageEnum.SPEC_REVIEW);
        assertNotNull(schema);
        // 依据 e2e_spec_review/SKILL.md:60「decision：仅 PASS、CONDITIONAL_PASS、REJECT」。
        // 曾经这里只有 {"type":"string"} 没有 enum：模型返回 CONDITIONAL_PASS 时前端查表查不到，
        // 落进自由文本分支变成 neutral 灰 —— 模型说了「有条件通过」，页面既不显示通过也不显示打回。
        assertTrue(schema.contains("\"enum\":[\"PASS\",\"CONDITIONAL_PASS\",\"REJECT\"]"),
                "③ decision 必须钉死 SKILL 的三个值；CONDITIONAL_PASS 不得漏（它是中间态）");
        for (String alias : new String[]{"APPROVED", "OK", "REJECTED", "DENY", "BLOCK", "NEED_MORE"}) {
            assertFalse(schema.contains(alias),
                    "schema 里不得出现合同外的猜测值 " + alias + "（那是第二份契约）");
        }
    }

    @Test
    @DisplayName("⑧⑩ 验证类用自己的 status 契约，不复用代码评审的 overallPassed")
    void verifyStagesUseOwnSchema() {        String unitVerify = AiOutputSchemas.of(SkillStageEnum.UNIT_TEST_VERIFY);
        String apiTest = AiOutputSchemas.of(SkillStageEnum.API_TEST);
        assertNotNull(unitVerify);
        assertNotNull(apiTest);
        assertTrue(unitVerify.contains("\"status\""), "⑧ 结论字段是 status（PASS/FAIL/NOT_VERIFIED）");
        assertTrue(unitVerify.contains("NOT_VERIFIED"), "必须把 NOT_VERIFIED 写进枚举，鼓励如实报告");
        assertTrue(unitVerify.contains("\"gateResults\""), "⑧ 门禁结论必须可结构化");
        assertFalse(unitVerify.contains("\"overallPassed\""), "⑧ 不是代码评审，不能沿用 overallPassed");
        assertTrue(apiTest.contains("\"caseResults\""), "⑩ 需要逐案例结果");
        assertTrue(apiTest.contains("\"coverage\""), "⑩ 需要覆盖矩阵");
    }

    @Test
    @DisplayName("②⑪ Markdown 阶段不给 JSON schema（否则模型会吐 JSON 包装）")
    void markdownStagesHaveNoJsonSchema() {
        assertTrue(AiOutputSchemas.of(SkillStageEnum.SPEC_GENERATE) == null);
        assertTrue(AiOutputSchemas.of(SkillStageEnum.TEST_REPORT) == null);
    }

    @Test
    @DisplayName("schema 里不得出现「覆盖率达到 100%」这类诱导编造的字样")
    void schemaDoesNotInviteFabricatedNumbers() {
        for (SkillStageEnum stage : new SkillStageEnum[]{SkillStageEnum.CODE_GENERATE,
                SkillStageEnum.CODE_REVIEW, SkillStageEnum.UNIT_TEST_VERIFY, SkillStageEnum.API_TEST}) {
            String schema = AiOutputSchemas.of(stage);
            assertNotNull(schema, "阶段 " + stage + " 应有 schema");
            assertFalse(schema.contains("100%"), "不得在 schema 里写死结论性数字");
        }
    }
}
