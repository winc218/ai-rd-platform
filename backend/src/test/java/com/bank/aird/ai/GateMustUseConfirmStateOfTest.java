package com.bank.aird.ai;

import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.repository.SkillRepository;
import com.bank.aird.repository.SkillVersionRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 门禁 {@code needsHumanConfirm} 必须与展示路径用同一条推导（{@link AiThreeState#confirmStateOf}）。
 *
 * <p><b>为什么要有这个类</b>：{@code AiRunQueryService} 的展示路径（toVo）写了「与门禁 :58 用同一条
 * 推导，不再各写一套」，但门禁自己用的是 {@code flag instanceof Boolean b → return b}、否则
 * {@code return Boolean.TRUE} 的另一套。注释在说一件代码没做的事，而且说的正是「已经统一了」。</p>
 *
 * <p><b>驱动用例来自写侧的真实形状，不是编的</b>：{@code RealAiGateway.java:383}（⑪ testReport）
 * 以 {@code recordSuccess(ctx, out, null, null, null)} 落库，于是
 * {@code parse_level_state = AiThreeState.parseStateOfSuccess(null) = NOT_APPLICABLE}
 * （{@code AiRunRecorder.java:108}），且 {@code exec_result_json} 里<b>没有</b>
 * {@code needsHumanConfirm} 键（{@code RealAiGateway.java:483-494} 只在非 null 时 put）。
 * 于是门禁把「该阶段没有解析链」当成「写的人没说」，⑪ 每次确认都被 {@code StageConfirmService:239} 抛 409。</p>
 *
 * <p><b>三态必须分得开</b>：{@code NOT_APPLICABLE}（不在这条链上）→ 不拦；
 * {@code UNKNOWN}（跑了链没得出级别 / 压根没写）→ 拦；{@code DECIDED} → 按 flag。
 * G3/G4 是反向锁：修 G1 不许把该拦的一起放掉。</p>
 */
class GateMustUseConfirmStateOfTest {

    private final SkillExecutionLogRepository logRepository = mock(SkillExecutionLogRepository.class);
    private final SkillRepository skillRepository = mock(SkillRepository.class);
    private final SkillVersionRepository skillVersionRepository = mock(SkillVersionRepository.class);

    private final AiRunQueryService service = new AiRunQueryService(
            logRepository, skillRepository, skillVersionRepository);

    /** ⑪ TEST_REPORT 的真实落库形状：级别无、结论无、状态 SUCCESS、级别状态 NOT_APPLICABLE。 */
    private static SkillExecutionLog notApplicableRow(String stage) {
        SkillExecutionLog r = new SkillExecutionLog();
        r.setId(1L);
        r.setRequirementId(2002L);
        r.setStage(stage);
        r.setAiMode("REAL");
        r.setExecStatus(AiRunRecorder.STATUS_SUCCESS);
        r.setModelName("deepseek-flash");
        r.setLatencyMs(900);
        r.setStartedAt(Instant.parse("2026-11-15T05:00:00Z"));
        r.setFinishedAt(Instant.parse("2026-11-15T05:00:00.900Z"));
        r.setExecResultJson("{\"json\":\"{}\"}");
        r.setParseLevelState(AiThreeState.NOT_APPLICABLE);
        r.setRound(0);
        return r;
    }

    @Test
    @DisplayName("G1 ⑪ TEST_REPORT：NOT_APPLICABLE 的行不许被门禁拦住（旧实现每次确认都 409）")
    void notApplicableTestReportMustNotBeBlocked() {
        when(logRepository.findByRequirementIdOrderByIdAsc(2002L))
                .thenReturn(List.of(notApplicableRow("TEST_REPORT")));

        Boolean answer = service.needsHumanConfirm(2002L, MergedStageEnum.TEST_REPORT);

        // confirmStateOf(null, NOT_APPLICABLE) == NOT_APPLICABLE → 「不适用」，门禁不该拦。
        assertEquals(Boolean.FALSE, answer,
                "该行 parse_level_state=NOT_APPLICABLE，是「不适用」不是「不知道」。"
                        + "门禁返回 TRUE 会让 ⑪ 每次确认都被 409 拦住，而展示路径同时说「不适用」，两边打架");
    }

    @Test
    @DisplayName("G2 ④ FEATURE_STORY：结构化适配分支同样不许被拦")
    void notApplicableFeatureStoryMustNotBeBlocked() {
        when(logRepository.findByRequirementIdOrderByIdAsc(2002L))
                .thenReturn(List.of(notApplicableRow("FEATURE_STORY_GENERATE")));

        Boolean answer = service.needsHumanConfirm(2002L, MergedStageEnum.FEATURE_STORY);

        assertEquals(Boolean.FALSE, answer,
                "RealAiGateway.java:213 同样以 null,null,null 落库，级别状态也是 NOT_APPLICABLE");
    }

    @Test
    @DisplayName("G3 反向锁：真·漏写（UNKNOWN）必须仍被拦住——修 G1 不许把该拦的也放掉")
    void unknownStillBlocked() {
        SkillExecutionLog unknown = notApplicableRow("TEST_REPORT");
        unknown.setParseLevelState(AiThreeState.UNKNOWN);
        when(logRepository.findByRequirementIdOrderByIdAsc(2002L)).thenReturn(List.of(unknown));

        Boolean answer = service.needsHumanConfirm(2002L, MergedStageEnum.TEST_REPORT);

        assertEquals(Boolean.TRUE, answer,
                "UNKNOWN = 跑了链但没得出级别 = 写的人没说，门禁必须拦住。"
                        + "G1 的修法若把 UNKNOWN 也放行，就是把「不知道」答成「不需要确认」");
    }

    @Test
    @DisplayName("G4 反向锁：DECIDED + needsHumanConfirm=false 不许拦")
    void decidedFalseNotBlocked() {
        SkillExecutionLog row = notApplicableRow("TEST_REPORT");
        row.setParseLevelState(AiThreeState.APPLIED);
        row.setExecResultJson("{\"needsHumanConfirm\":false}");
        when(logRepository.findByRequirementIdOrderByIdAsc(2002L)).thenReturn(List.of(row));

        assertEquals(Boolean.FALSE, service.needsHumanConfirm(2002L, MergedStageEnum.TEST_REPORT),
                "写的人明确说了不需要确认，门禁不许拦");
    }

    @Test
    @DisplayName("G5 反向锁：DECIDED + needsHumanConfirm=true 必须拦")
    void decidedTrueBlocked() {
        SkillExecutionLog row = notApplicableRow("TEST_REPORT");
        row.setParseLevelState(AiThreeState.APPLIED);
        row.setExecResultJson("{\"needsHumanConfirm\":true}");
        when(logRepository.findByRequirementIdOrderByIdAsc(2002L)).thenReturn(List.of(row));

        assertEquals(Boolean.TRUE, service.needsHumanConfirm(2002L, MergedStageEnum.TEST_REPORT),
                "写的人明确说了要人工确认，门禁必须拦");
    }

    /**
     * G6：④ 的真实形状——{@code parse_level_state = NOT_APPLICABLE} 但结论键<b>明确写了 false</b>。
     *
     * <p>这条把「不适用」和「已决定」两个维度绑在一起看：flag 是 Boolean 时 {@code confirmStateOf}
     * 一律返回 {@code DECIDED}，所以结论必须是 flag 的值，不能被 parseLevelState 影响。
     * 修 G1 时若写成「NOT_APPLICABLE 就 return false」而不先看 flag，这条会红。</p>
     */
    @Test
    @DisplayName("G6 交叉锁：NOT_APPLICABLE + flag=true 仍必须拦（flag 优先于级别状态）")
    void notApplicableButFlagTrueStillBlocked() {
        SkillExecutionLog row = notApplicableRow("TEST_REPORT");
        row.setExecResultJson("{\"needsHumanConfirm\":true}");
        when(logRepository.findByRequirementIdOrderByIdAsc(2002L)).thenReturn(List.of(row));

        assertEquals(Boolean.TRUE, service.needsHumanConfirm(2002L, MergedStageEnum.TEST_REPORT),
                "parse_level_state=NOT_APPLICABLE 只说明「没走解析链」，不等于「写的人没表态」。"
                        + "这一行写了 needsHumanConfirm=true，门禁必须按 true 拦");
    }

    /**
     * G7：整个阶段一条成功留痕都没有 —— 这是「不适用」，不是「不知道」，返回 null 不阻塞。
     *
     * <p>这条是既有行为（{@code :85 return null}），写在这里是为了让「NOT_APPLICABLE」和
     * 「压根没跑过」两种不拦的路径各有独立断言，将来改任一条时另一半不会被顺手改坏。</p>
     */
    @Test
    @DisplayName("G7 对照：一条成功留痕都没有 → null（不阻塞既有流程）")
    void noSuccessfulRowReturnsNull() {
        when(logRepository.findByRequirementIdOrderByIdAsc(2003L)).thenReturn(List.of());

        assertEquals(null, service.needsHumanConfirm(2003L, MergedStageEnum.TEST_REPORT),
                "还没跑过 AI 不算「需人工确认」，返回 null 让调用方按「未确认」处理");
    }
}
