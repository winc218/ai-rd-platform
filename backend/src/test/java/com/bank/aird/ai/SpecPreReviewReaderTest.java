package com.bank.aird.ai;

import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.SkillExecutionLog;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ③ 预评审「刷新后还能看见」的读取契约。
 *
 * <p>这块补的是一个用户已经撞到的洞：`POST /spec/pre-review` 真跑、留痕可查，
 * 但 `GET /spec` 不返回任何评审结果，**刷新页面意见就消失了**，像从没评过。</p>
 *
 * <p>读侧只能从留痕取（不再建第二张结果表，避免两个真相源），于是判据全部压在
 * 「怎么从一堆留痕里挑出该显示的那一条」上。三条硬约束：</p>
 * <ol>
 *   <li><b>必须按版本匹配</b>：预评审意见针对某一版需规。v1 的意见配 v2 的正文，
 *       就是新造一条假话。匹配不上宁可返回 null，也不能"最近一条拿来凑"。</li>
 *   <li><b>老数据没有 specVersion 就不认</b>：无法证明它评的是当前版本。</li>
 *   <li><b>失败也要读得出来</b>：同一版本最近一次是失败时，返回那一行并带
 *       `execStatus=FAILED` + 原因。显示成空态会被读成"没评过"，而实际是"评了、挂了"
 *       ——两者下一步该做的事不一样。</li>
 * </ol>
 */
class SpecPreReviewReaderTest {

    private static final Long REQ = 1L;

    /**
     * 造一行留痕，**按生产的真实形状**分两列：
     *
     * <ul>
     *   <li>{@code exec_result_json} 只放元数据（`specVersion` / `needsHumanConfirm` / `message`）
     *       —— 这是 {@code AiRunRecorder.recordSuccess(..., extra)} 写进去的；</li>
     *   <li>{@code structured_output_json} 放模型/演示产出的正文（`score` / `decision` /
     *       `issues` / `suggestions` / `summary`）—— 这是 {@code rawOutput} 那一列。</li>
     * </ul>
     *
     * <p>第一版夹具把 score/decision 也塞进元数据里，读侧在自己的假设上全绿，
     * 真机一跑才发现生产从不这么写。**夹具长得不像生产，测试就是在自证。</**</p>
     */
    private static SkillExecutionLog row(long id, String status, Integer specVersion,
                                         Integer score, String decision, Map<String, Object> extra) {
        Map<String, Object> meta = new LinkedHashMap<>();
        if (specVersion != null) {
            meta.put("specVersion", specVersion);
        }
        meta.put("needsHumanConfirm", Boolean.FALSE);

        Map<String, Object> structured = new LinkedHashMap<>();
        if (score != null) {
            structured.put("score", score);
        }
        if (decision != null) {
            structured.put("decision", decision);
        }
        if (extra != null) {
            for (String displayKey : new String[]{"summary", "issues", "suggestions"}) {
                if (extra.containsKey(displayKey)) {
                    structured.put(displayKey, extra.get(displayKey));
                }
            }
            // 失败原因在元数据那一列（失败路径 writeFailureRow 写 message）
            if (extra.containsKey("message")) {
                meta.put("message", extra.get("message"));
            }
        }

        SkillExecutionLog r = new SkillExecutionLog();
        r.setId(id);
        r.setRequirementId(REQ);
        r.setStage("SPEC_REVIEW");
        r.setExecStatus(status);
        r.setAiMode("REAL");
        r.setParseLevel(1);
        r.setParseLevelState(AiThreeState.APPLIED);
        r.setExecResultJson(JsonUtil.toJson(meta));
        r.setStructuredOutputJson(structured.isEmpty() ? null : JsonUtil.toJson(structured));
        r.setFinishedAt(Instant.parse("2026-11-15T07:00:00Z"));
        return r;
    }

    @Test
    void emptyLogsYieldNull() {
        assertNull(SpecPreReviewReader.pickLatest(List.of(), 1),
                "没有任何留痕时必须是 null（前端据此显示空态），不是空对象");
        assertNull(SpecPreReviewReader.pickLatest(null, 1));
    }

    @Test
    void successOfSameVersionIsReturnedWithAllDisplayFields() {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("summary", "需规覆盖了主流程");
        extra.put("issues", List.of("缺少异常分支"));
        extra.put("suggestions", List.of("补充超时处理"));
        SkillExecutionLog r = row(100L, AiRunRecorder.STATUS_SUCCESS, 2, 78, "CONDITIONAL", extra);

        Map<String, Object> out = SpecPreReviewReader.pickLatest(List.of(r), 2);

        assertNotNull(out);
        assertEquals(2, out.get("specVersion"));
        assertEquals("REAL", out.get("aiMode"));
        assertEquals(AiRunRecorder.STATUS_SUCCESS, out.get("execStatus"));
        assertEquals(78, out.get("score"));
        assertEquals("CONDITIONAL", out.get("decision"));
        assertEquals("需规覆盖了主流程", out.get("summary"));
        assertEquals(List.of("缺少异常分支"), out.get("issues"));
        assertEquals(List.of("补充超时处理"), out.get("suggestions"));
        assertEquals("HUMAN", out.get("finalDecisionBy"), "AI 只出建议，拍板权永远在人");
        assertEquals(1, out.get("parseLevel"));
        assertEquals(AiThreeState.APPLIED, out.get("parseLevelState"));
        assertEquals(100L, out.get("executionId"), "要能让前端回查这条留痕");
        assertNotNull(out.get("executedAt"));
    }

    /**
     * 最重要的一条：跨版本不得误配。
     *
     * <p>v2 的留痕比 v1 新，但当前正文是 v1 —— 必须继续往前找到 v1 那条，
     * 而不是把 v2 的意见贴到 v1 的正文上。</p>
     */
    @Test
    void newerReviewOfAnotherVersionIsSkipped() {
        SkillExecutionLog v1 = row(100L, AiRunRecorder.STATUS_SUCCESS, 1, 60, "REJECT", null);
        SkillExecutionLog v2 = row(200L, AiRunRecorder.STATUS_SUCCESS, 2, 90, "PASS", null);

        Map<String, Object> out = SpecPreReviewReader.pickLatest(List.of(v1, v2), 1);

        assertNotNull(out);
        assertEquals(1, out.get("specVersion"), "取到的必须是 v1 那条");
        assertEquals(60, out.get("score"));
    }

    @Test
    void allReviewsOfOtherVersionsYieldNull() {
        SkillExecutionLog v1 = row(100L, AiRunRecorder.STATUS_SUCCESS, 1, 60, "REJECT", null);
        assertNull(SpecPreReviewReader.pickLatest(List.of(v1), 3),
                "只有 v1 的留痕、当前是 v3 → 无法证明意见适用于当前版本，必须 null");
    }

    @Test
    void legacyRowWithoutSpecVersionIsNotTrusted() {
        SkillExecutionLog noVersion = row(100L, AiRunRecorder.STATUS_SUCCESS, null, 88, "PASS", null);
        assertNull(SpecPreReviewReader.pickLatest(List.of(noVersion), 1),
                "没有 specVersion 的老留痕无法证明它评的是哪一版，不许拿来充数");
    }

    @Test
    void failureOfCurrentVersionIsReturnedAsFailureNotAsNothing() {
        SkillExecutionLog failed = row(150L, AiRunRecorder.STATUS_FAILED, 2, null, null,
                Map.of("message", "模型输出未能解析（HTTP 502）"));

        Map<String, Object> out = SpecPreReviewReader.pickLatest(List.of(failed), 2);

        assertNotNull(out, "失败了也要读得出来——空态会被误读成「没评过」");
        assertEquals(AiRunRecorder.STATUS_FAILED, out.get("execStatus"));
        assertEquals("模型输出未能解析（HTTP 502）", out.get("errorMessage"));
        assertFalse(out.containsKey("score"), "失败行没有评分，不许补一个 0（那是把「不知道」写成「0 分」）");
        assertFalse(out.containsKey("decision"));
    }

    @Test
    void newestMatchingVersionWinsRegardlessOfInputOrder() {
        SkillExecutionLog older = row(100L, AiRunRecorder.STATUS_SUCCESS, 2, 40, "REJECT", null);
        SkillExecutionLog newer = row(300L, AiRunRecorder.STATUS_SUCCESS, 2, 70, "CONDITIONAL", null);
        SkillExecutionLog middle = row(200L, AiRunRecorder.STATUS_SUCCESS, 2, 50, "REJECT", null);

        List<SkillExecutionLog> shuffled = new ArrayList<>(List.of(newer, older, middle));
        Map<String, Object> out = SpecPreReviewReader.pickLatest(shuffled, 2);

        assertNotNull(out);
        assertEquals(300L, out.get("executionId"), "同一版本有多条时取最新（id 最大）那条");
        assertEquals(70, out.get("score"));
    }

    /** 三态必须原样带出：前端靠 state 区分「不适用」与「不知道」。 */
    @Test
    void triStateFieldsAreCarriedVerbatim() {
        SkillExecutionLog r = row(100L, AiRunRecorder.STATUS_UNKNOWN, 2, 55, "PASS", null);
        r.setParseLevel(null);
        r.setParseLevelState(AiThreeState.UNKNOWN);

        Map<String, Object> out = SpecPreReviewReader.pickLatest(List.of(r), 2);

        assertNotNull(out);
        assertEquals(AiThreeState.UNKNOWN, out.get("parseLevelState"));
        assertTrue(out.containsKey("needsHumanConfirm"), "键必须在，值可以为 null");
        assertEquals(AiThreeState.DECIDED, out.get("needsHumanConfirmState"));
    }

    /**
     * 两列都要读：元数据在 {@code exec_result_json}，展示内容在 {@code structured_output_json}。
     *
     * <p>只读第一列的话，页面上会出现「刷新前有评分和问题清单、刷新后只剩一个空壳意见」
     * ——同一份意见，刷新前后内容不一样，这本身就是新的不一致。</p>
     */
    @Test
    void displayFieldsComeFromStructuredOutputAndMetadataFromResultJson() {
        SkillExecutionLog r = row(100L, AiRunRecorder.STATUS_SUCCESS, 3, 82, "PASS",
                Map.of("summary", "覆盖完整", "issues", List.of("无")));

        Map<String, Object> out = SpecPreReviewReader.pickLatest(List.of(r), 3);

        assertNotNull(out);
        assertEquals(3, out.get("specVersion"), "版本来自元数据列");
        assertEquals(82, out.get("score"), "评分来自结构化输出列");
        assertEquals("PASS", out.get("decision"));
        assertEquals("覆盖完整", out.get("summary"));
        assertEquals(List.of("无"), out.get("issues"));
    }

    /** 结构化输出缺失（老行/被裁剪）时：照常返回意见，但**不许补 0 分**。 */
    @Test
    void missingStructuredOutputYieldsOpinionWithoutInventedScore() {
        SkillExecutionLog r = row(100L, AiRunRecorder.STATUS_SUCCESS, 3, null, null, null);

        Map<String, Object> out = SpecPreReviewReader.pickLatest(List.of(r), 3);

        assertNotNull(out);
        assertFalse(out.containsKey("score"), "拿不到评分就不写这个键——写 0 会被渲染成差评");
        assertFalse(out.containsKey("decision"));
    }

    /** 失败行即使有结构化输出，也不许把里面的评分当成结论显示。 */
    @Test
    void failedRowIgnoresStructuredOutputScores() {
        SkillExecutionLog failed = row(150L, AiRunRecorder.STATUS_FAILED, 2, 90, "PASS",
                Map.of("message", "解析失败"));
        Map<String, Object> out = SpecPreReviewReader.pickLatest(List.of(failed), 2);

        assertNotNull(out);
        assertFalse(out.containsKey("score"), "失败时模型输出不可信，不能拿它的评分当结果");
        assertFalse(out.containsKey("decision"));
        assertEquals("解析失败", out.get("errorMessage"));
    }
}
