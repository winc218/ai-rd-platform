package com.bank.aird.ai;

import com.bank.aird.dto.ai.AiExecutionVO;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 解析链三态 + 门禁三态：<b>「不知道」必须能一路传到界面，不许在任何一个岔口被压成 false</b>。
 *
 * <p><b>为什么需要这个类</b>：同一条留痕行上存在两种「否定」，它们在库里长得一样、在业务上相反：</p>
 *
 * <ul>
 *   <li>{@code false} —— <b>知道、答否</b>（Mock 行：这个阶段压根没有解析链，不需要人工核对）</li>
 *   <li>{@code 键缺失 / null} —— <b>不知道</b>（失败行，或写入方漏写）</li>
 * </ul>
 *
 * <p>用 {@code boolean} 表达时，第二种会被压成第一种：门禁把它当「不需要人工核对」直接放行
 * （{@code AiRunQueryService:83} 在 {@code flag == null} 时也执行 {@code return false}），
 * 前端把它当「不需要确认」不渲染勾选框（{@code ConfirmBar.tsx:282} 只在 {@code === true} 时渲染）。
 * <b>两边都以为对方在拦。</b></p>
 *
 * <p>本类钉四件事，全部钉在<b>留痕侧</b>（数据事实），不钉前端渲染：</p>
 * <ol>
 *   <li>{@code AiExecutionVO.needsHumanConfirm} 是 {@code Boolean}，能表达 null；</li>
 *   <li>{@code AiExecutionVO} 同时有 {@code parseLevelState} 与 {@code needsHumanConfirmState}，
 *       与 {@code Integer parseLevel} <b>并列</b>（合并等于让两种取值共用 null，正是要治的病）；</li>
 *   <li>门禁读侧：三态各自有归宿，<b>键缺失必须 fail-closed</b>（→ 要求人工核对，不是放行）；</li>
 *   <li>{@code toVo}：同一条行上的状态由该行自己写下的事实决定，<b>不靠读 {@code ai_mode} 反推</b>
 *       —— 反推等于把「MOCK 是唯一合法的缺席者」永久刻进读侧，明天任何新写入方漏写都无法被发现。</li>
 * </ol>
 */
class AiExecutionThreeStateContractTest {

    private final SkillExecutionLogRepository logRepository = mock(SkillExecutionLogRepository.class);
    private final SkillRepository skillRepository = mock(SkillRepository.class);
    private final SkillVersionRepository skillVersionRepository = mock(SkillVersionRepository.class);

    private final AiRunQueryService service = new AiRunQueryService(
            logRepository, skillRepository, skillVersionRepository);

    private static SkillExecutionLog row(String aiMode, String execStatus, String resultJson) {
        SkillExecutionLog r = new SkillExecutionLog();
        r.setId(1L);
        r.setRequirementId(1001L);
        r.setStage("SPEC_REVIEW");
        r.setAiMode(aiMode);
        r.setExecStatus(execStatus);
        r.setModelName("deepseek-flash");
        r.setLatencyMs(1200);
        r.setStartedAt(Instant.parse("2026-11-15T04:00:00Z"));
        r.setFinishedAt(Instant.parse("2026-11-15T04:00:01.200Z"));
        r.setExecResultJson(resultJson);
        r.setRound(0);
        return r;
    }

    private static SkillExecutionLog rowWithState(String aiMode, String execStatus,
                                                  String resultJson, String parseLevelState) {
        SkillExecutionLog r = row(aiMode, execStatus, resultJson);
        r.setParseLevelState(parseLevelState);
        return r;
    }

    private void stubRows(SkillExecutionLog... rows) {
        when(logRepository.findByRequirementIdOrderByIdAsc(1001L)).thenReturn(List.of(rows));
        when(logRepository.findByRequirementIdOrderByIdAsc(1L)).thenReturn(List.of(rows));
        // detail(1L) 走的是 findById（AiRunQueryService:137），与门禁读侧的
        // findByRequirementIdOrderByIdAsc 是两个仓库方法：只桩前者会让 toVo 用例
        // 全部抛「执行记录不存在」，看起来像实现错，其实是桩没覆盖。
        when(logRepository.findById(1L))
                .thenReturn(rows.length == 0 ? java.util.Optional.empty()
                        : java.util.Optional.of(rows[rows.length - 1]));
    }

    // ---------- ① VO 契约 ----------

    @Test
    @DisplayName("T1 AiExecutionVO.needsHumanConfirm 必须是 Boolean 包装类型，否则 null 在构造期就被压成 false")
    void voNeedsHumanConfirmMustBeBoxedBoolean() throws Exception {
        java.lang.reflect.RecordComponent comp = java.util.Arrays
                .stream(AiExecutionVO.class.getRecordComponents())
                .filter(c -> c.getName().equals("needsHumanConfirm"))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "AiExecutionVO 没有 needsHumanConfirm 字段"));
        assertEquals(Boolean.class, comp.getType(),
                "必须是 Boolean 而不是 boolean：基本类型让「不知道」在 VO 里无法存在");
    }

    @Test
    @DisplayName("T2 AiExecutionVO 必须有 parseLevelState 与 needsHumanConfirmState，与 Integer parseLevel 并列不合并")
    void voMustCarryBothStateFields() throws Exception {
        java.util.Set<String> names = java.util.Arrays.stream(AiExecutionVO.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .collect(java.util.stream.Collectors.toSet());
        assertTrue(names.contains("parseLevelState"),
                "缺 parseLevelState → 前端只能靠 stage 白名单反推「哪些阶段有解析链」，"
                        + "而 ④ 一个阶段里两条分支状态不同，按 stage 推必然错。实际字段=" + names);
        assertTrue(names.contains("needsHumanConfirmState"),
                "缺 needsHumanConfirmState → Boolean 只能表达两个值，"
                        + "「知道、答否」与「不知道」在 VO 上仍然分不开。实际字段=" + names);
    }

    // ---------- ② 门禁读侧 ----------

    @Test
    @DisplayName("T3 门禁：键缺失（写入方漏写）必须 fail-closed 返回 true，不许当成「不需要人工核对」")
    void gateFailsClosedWhenKeyMissing() {
        stubRows(row("REAL", AiRunRecorder.STATUS_SUCCESS, "{\"skillApplied\":true}"));
        assertEquals(Boolean.TRUE, service.needsHumanConfirm(1001L, MergedStageEnum.SPEC_REVIEW),
                "键缺失 = 不知道 = 必须要求人工核对。返回 false 等于把沉默当事实读，"
                        + "门禁会静默放行——而用户看不见，因为不弹提示正是它正常工作的样子。");
    }

    @Test
    @DisplayName("T4 门禁：显式 false 返回 false（知道、答否），与「键缺失」相反")
    void gateReturnsFalseWhenExplicitlyDecided() {
        stubRows(row("MOCK", AiRunRecorder.STATUS_SUCCESS,
                "{\"skillApplied\":false,\"needsHumanConfirm\":false}"));
        assertEquals(Boolean.FALSE, service.needsHumanConfirm(1001L, MergedStageEnum.SPEC_REVIEW),
                "显式写了 false 就是「知道、答否」，不许因为它是 Mock 行就另眼看待");
    }

    @Test
    @DisplayName("T5 门禁：显式 true 返回 true")
    void gateReturnsTrueWhenExplicitlyRequired() {
        stubRows(row("REAL", AiRunRecorder.STATUS_HUMAN_CONFIRM,
                "{\"needsHumanConfirm\":true,\"parseLevel\":4}"));
        assertEquals(Boolean.TRUE, service.needsHumanConfirm(1001L, MergedStageEnum.SPEC_REVIEW));
    }

    @Test
    @DisplayName("T6 门禁：查不到任何留痕时返回 null（不知道），不再是 false")
    void gateReturnsNullWhenNoRow() {
        stubRows();
        assertNull(service.needsHumanConfirm(1001L, MergedStageEnum.SPEC_REVIEW),
                "一条记录都没有 = 不知道。调用方（StageConfirmService）必须据此 fail-closed。");
    }

    // ---------- ③ toVo 三态 ----------

    @Test
    @DisplayName("T7 toVo：显式 false 的行 → needsHumanConfirm=false 且状态 DECIDED")
    void toVoDecidedFalse() {
        stubRows(row("MOCK", AiRunRecorder.STATUS_SUCCESS,
                "{\"skillApplied\":false,\"needsHumanConfirm\":false}"));
        AiExecutionVO vo = service.detail(1L);
        assertEquals(Boolean.FALSE, vo.needsHumanConfirm());
        assertEquals("DECIDED", vo.needsHumanConfirmState(),
                "有明确结论（false）时说 DECIDED，不说 NOT_APPLICABLE");
    }

    @Test
    @DisplayName("T8 toVo：键缺失的行 → needsHumanConfirm=null 且状态 UNKNOWN（不许压成 false）")
    void toVoUnknownWhenKeyMissing() {
        stubRows(row("REAL", AiRunRecorder.STATUS_SUCCESS, "{\"skillApplied\":true}"));
        AiExecutionVO vo = service.detail(1L);
        assertNull(vo.needsHumanConfirm(),
                "键缺失必须留 null：压成 false 就是「不知道」伪装成「不需要确认」");
        assertEquals("UNKNOWN", vo.needsHumanConfirmState());
    }

    @Test
    @DisplayName("T9 toVo：本行 parse_level_state=NOT_APPLICABLE → needsHumanConfirmState=NOT_APPLICABLE（读本行事实，不读 ai_mode）")
    void toVoNotApplicableComesFromRowFactNotAiMode() {
        // 故意把 ai_mode 写成 REAL：若实现靠 `!"MOCK".equals(ai_mode)` 反推不适用，
        // 这一行会被判成 UNKNOWN 而不是 NOT_APPLICABLE。
        stubRows(rowWithState("REAL", AiRunRecorder.STATUS_SUCCESS,
                "{\"skillApplied\":false}", "NOT_APPLICABLE"));
        AiExecutionVO vo = service.detail(1L);
        assertEquals("NOT_APPLICABLE", vo.needsHumanConfirmState(),
                "「本阶段无解析链」是写入方写在行上的事实，读侧只负责转述，不许自己推断");
        assertNull(vo.needsHumanConfirm());
    }

    @Test
    @DisplayName("T10 toVo：parseLevelState 原样透传，不在读侧重新解释")
    void toVoPassesParseLevelStateThrough() {
        SkillExecutionLog r = rowWithState("REAL", AiRunRecorder.STATUS_SUCCESS,
                "{\"needsHumanConfirm\":true,\"parseLevel\":4}", "APPLIED");
        // parse_level 的权威来源是列本身（AiRunRecorder 落库时从同一个值写列），
        // 不是 execResultJson 里那份副本：VO.parseLevel 读的是 r.getParseLevel()。
        r.setParseLevel(4);
        stubRows(r);
        AiExecutionVO vo = service.detail(1L);
        assertEquals("APPLIED", vo.parseLevelState());
        assertEquals(Integer.valueOf(4), vo.parseLevel());
    }

    // ---------- ④ 推导出口本身 ----------

    @Test
    @DisplayName("T11 confirmStateOf 只有一个重载：签名里必须带 parseLevelState，不许有分不出「不适用」的单参版本")
    void confirmStateOfHasExactlyOneOverloadCarryingParseLevelState() {
        java.util.List<java.lang.reflect.Method> m =
                java.util.Arrays.stream(AiThreeState.class.getDeclaredMethods())
                        .filter(x -> x.getName().equals("confirmStateOf"))
                        .toList();
        assertEquals(1, m.size(),
                "confirmStateOf 只能有一个出口。曾经有过单参 Boolean 重载，它把 null 一律判成"
                        + " NOT_APPLICABLE，在本轮改造前每个调用点都对——那种「靠调用点集合守住」的代码"
                        + "正是这轮在清的病：多接一个「跑了链但没得出级别」的阶段，它就把缺陷贴成"
                        + "「设计如此」，且没有任何一处会报错。实际重载数=" + m.size());
        assertEquals(2, m.get(0).getParameterCount(),
                "唯一出口必须同时收 (flag, parseLevelState)：区分「不适用」与「不知道」的依据"
                        + "只能在第二个参数里，少一个参就等于让它猜");
    }

    @Test
    @DisplayName("T12 门面这条链：②⑪ 无解析链 → NOT_APPLICABLE；跑了链却没给结论 → UNKNOWN（不许都说成不适用）")
    void facadeStateDistinguishesNotApplicableFromUnknown() {
        // ②⑪ 这类纯文本阶段：parseLevel 为 null 是「本阶段不产生级别」。
        assertEquals("NOT_APPLICABLE",
                AiThreeState.confirmStateOf(null,
                        AiThreeState.parseStateOfSuccess(null)),
                "②⑪ 的 null 是写的人明确知道没进解析链 → 不适用");
        // 将来任何「跑了解析链但 needsHumanConfirm 没给出来」的阶段：parse_level 有值（APPLIED），
        // 所以它是 UNKNOWN，不能被上一行的规则顺手贴成「设计如此」。
        assertEquals("UNKNOWN",
                AiThreeState.confirmStateOf(null,
                        AiThreeState.parseStateOfSuccess(4)),
                "跑了链（parseLevel 有真值）却没写结论 → 这是漏写，不是不适用");
        // 反面：失败路径的 null 级别是「链跑了没跑出级别」，也不许被当成不适用。
        assertEquals("UNKNOWN",
                AiThreeState.confirmStateOf(null,
                        AiThreeState.parseStateOfFailure(null)),
                "失败路径的 null 级别 = 链跑了没跑出级别，与 ②⑪ 的「本来就没这条链」是两件事");
    }
}
