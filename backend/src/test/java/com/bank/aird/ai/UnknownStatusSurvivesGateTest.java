package com.bank.aird.ai;

import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.repository.SkillRepository;
import com.bank.aird.repository.SkillVersionRepository;
import com.bank.aird.service.parse.ParseQualityRecorder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@code execStatus='UNKNOWN'}（写的人没给结论）**必须活着穿过门禁**，不许被当成「不算数的留痕」吞掉。
 *
 * <p><b>为什么需要这个类</b>：{@code UNKNOWN} 这一档是今天新开的，它一出生就踩在一个<b>没有护栏的
 * 假设</b>上——读侧 {@code AiRunQueryService:71-73} 用<b>黑名单</b>跳过留痕：</p>
 *
 * <pre>
 * if (row.getExecStatus() == null || AiRunRecorder.STATUS_FAILED.equals(row.getExecStatus())) {
 *     continue;
 * }
 * </pre>
 *
 * <p>只跳 {@code FAILED}，{@code UNKNOWN} 不在名单里，所以今天它安全。但这是<b>运气不是设计</b>：
 * 只要有人为了别的原因把这段改成白名单（只认 SUCCESS/DEGRADED/VALIDATION_FAILED），
 * {@code UNKNOWN} 就会静默消失——「静默消失」和「答错」不同，它连一行日志都不留，
 * 事后无法从库里分辨「从没有这条留痕」和「有但被跳过了」。</p>
 *
 * <p>本类钉两件事：</p>
 * <ol>
 *   <li>三处状态清单里有同一个 {@code UNKNOWN}（{@code AiRunRecorder} / {@code ParseQualityRecorder}）；
 *       一份清单漏一个值，下一个人就会以为那个值不存在。</li>
 *   <li>一条 {@code execStatus=UNKNOWN} 且 {@code exec_result_json} 里<b>没有</b>
 *       {@code needsHumanConfirm} 键的留痕，门禁读到它时返回 {@code Boolean.TRUE}（拦住），
 *       不是 {@code null}、不是 {@code false}——「不知道 → 拦住」这个方向不能因为状态列多了个值就断。</li>
 * </ol>
 */
class UnknownStatusSurvivesGateTest {

    private final SkillExecutionLogRepository logRepository = mock(SkillExecutionLogRepository.class);
    private final SkillRepository skillRepository = mock(SkillRepository.class);
    private final SkillVersionRepository skillVersionRepository = mock(SkillVersionRepository.class);

    private final AiRunQueryService service = new AiRunQueryService(
            logRepository, skillRepository, skillVersionRepository);

    /** 一条 UNKNOWN 留痕：跑了链、需要人看与否没人写（键缺失），状态列如实写 UNKNOWN。 */
    private static SkillExecutionLog unknownRow() {
        SkillExecutionLog r = new SkillExecutionLog();
        r.setId(1L);
        r.setRequirementId(1001L);
        r.setStage("SPEC_REVIEW");
        r.setAiMode("REAL");
        r.setExecStatus(AiRunRecorder.STATUS_UNKNOWN);
        r.setModelName("deepseek-flash");
        r.setLatencyMs(1200);
        r.setStartedAt(Instant.parse("2026-11-15T04:00:00Z"));
        r.setFinishedAt(Instant.parse("2026-11-15T04:00:01.200Z"));
        // 关键：有 json、但没有 needsHumanConfirm 键 —— 这就是「写的人没说」的形状
        r.setExecResultJson("{\"json\":\"{}\"}");
        r.setParseLevelState(AiThreeState.APPLIED);
        r.setRound(0);
        return r;
    }

    @Test
    @DisplayName("U1 三个状态清单里必须都有 UNKNOWN：一份漏登记，下一个人就会以为这个值不存在")
    void unknownStatusRegisteredEverywhere() throws Exception {
        Object fromRecorder = AiRunRecorder.class.getField("STATUS_UNKNOWN").get(null);
        Object fromQuality = ParseQualityRecorder.class.getField("STATUS_UNKNOWN").get(null);
        assertEquals("UNKNOWN", fromRecorder,
                "AiRunRecorder 是读侧判读行为时查的那张表，漏了这一档，读侧就不知道它存在");
        assertEquals("UNKNOWN", fromQuality,
                "ParseQualityRecorder 是这一档的写入方，两处必须是同一个字面量");
    }

    @Test
    @DisplayName("U2 UNKNOWN 留痕不许被门禁跳过：键缺失必须答 true（拦），不是 null 也不是 false")
    void unknownStatusRowIsNotSkippedAndAnswersTrue() {
        when(logRepository.findByRequirementIdOrderByIdAsc(1001L))
                .thenReturn(List.of(unknownRow()));

        Boolean answer = service.needsHumanConfirm(1001L, MergedStageEnum.SPEC_REVIEW);

        // 三项分开断言：返回 null 意味着「整条留痕没被看见」（被 continue 跳过了），
        // 返回 false 意味着「不知道被答成不需要」——两种都比答错更糟，要能分辨是哪种。
        assertTrue(answer != null,
                "返回 null = 这条 UNKNOWN 留痕被门禁当成「不存在」跳过了。"
                        + "静默消失比答错更糟：库里从此分不出「没有留痕」和「有但被吞了」");
        assertEquals(Boolean.TRUE, answer,
                "键缺失 = 写的人没说结论，门禁必须 fail-closed 拦住；"
                        + "答 false 就是把「不知道」写成「不需要确认」");
    }

    @Test
    @DisplayName("U3 反面控制：同样的 json 但状态是 FAILED，门禁确实会跳过它——证明 U2 测的是状态列的作用")
    void failedRowIsSkippedSoNullComesBack() {
        SkillExecutionLog failedRow = unknownRow();
        failedRow.setExecStatus(AiRunRecorder.STATUS_FAILED);
        when(logRepository.findByRequirementIdOrderByIdAsc(1001L))
                .thenReturn(List.of(failedRow));

        Boolean answer = service.needsHumanConfirm(1001L, MergedStageEnum.SPEC_REVIEW);

        // 这一步不是给 FAILED 定规格，而是给 U2 做对照：把状态换成 FAILED 后返回 null，
        // 说明 U2 里那条 UNKNOWN 留痕真的进了循环、真的被读到，而不是因为别的原因碰巧返回了 TRUE。
        assertEquals(null, answer,
                "FAILED 是唯一被跳过的状态；若这里不跳，U2 就无法证明它测的是状态列而不是别的东西");
    }
}
