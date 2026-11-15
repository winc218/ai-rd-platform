package com.bank.aird.service.parse;

import com.bank.aird.ai.AiThreeState;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.AiParseConfig;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.repository.SkillExecutionLogRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 第三个 writer 也要贴 {@code parse_level_state}，否则它写出的行永远对不上账。
 *
 * <p><b>缺陷机制</b>：{@code skill_execution_log} 有三个写者会写 {@code parse_level}——
 * {@code AiRunRecorder} 的成功路径、失败路径，以及 {@code ParseQualityRecorder}
 * （生产上只有 {@code RepoScopeResolver.inferForRequirement} 会真的调到它）。
 * 前两个在 V29 那批已经贴上了 {@code parse_level_state}，<b>这一个没有</b>。</p>
 *
 * <p>于是它写出的每一行都长成「{@code parse_level} 有真值、{@code parse_level_state} 是 NULL」，
 * 而 V29 给 {@code parse_level_state} 的口径是<b>可空且无默认值，此后任何 NULL 都只可能是漏写</b>
 * （历史行已经在 {@code V29:56} 显式回填成 {@code UNKNOWN}）。所以这一行的 NULL 不是「不知道」，
 * 是「写者忘了说」——两者在库里的形状完全一样，分不出来。</p>
 *
 * <p><b>为什么补 {@code APPLIED} 而不是 {@code UNKNOWN}</b>：能走到 {@code record(...)} 就说明
 * 解析链真的跑过且算出了级别（{@code parsed.level()} 是 {@code int}，方法签名就保证了有值）。
 * 补 {@code UNKNOWN} 等于把「漏写」永久伪装成「不知道」——那就再也修不好了，因为事后无法区分
 * 这行到底是当时的漏写，还是当时真的没结论。</p>
 *
 * <p><b>为什么钉在这里而不是改读侧兜底</b>：读侧兜底（「state 是 NULL 就按 level 反推 APPLIED」）
 * 会让同一个字段有两个真相来源，而且它只对<b>已经写坏的行</b>生效，新写坏的行照样写坏。
 * 判断该由写者给出。</p>
 *
 * <p>这条断言对应的库级判据是：
 * {@code SELECT COUNT(*) FROM skill_execution_log WHERE parse_level IS NOT NULL AND parse_level_state IS NULL}
 * 必须为 0。单测能守住的只是「这个写者会贴 state」，真正跑一遍库仍需真机留痕。</p>
 */
class ParseQualityRecorderLevelStateTest {

    private final SkillExecutionLogRepository logRepository = mock(SkillExecutionLogRepository.class);
    private final List<SkillExecutionLog> saved = new ArrayList<>();

    private ParseQualityRecorder recorder() {
        AiParseConfig config = mock(AiParseConfig.class);
        // record(...) 的第一道闸：不打开就一行都不写，测试会以「没捕获到行」的方式失败，
        // 那种失败看起来像判据写错，其实是配置没桩。
        when(config.isRecordQuality()).thenReturn(true);
        when(logRepository.save(any(SkillExecutionLog.class))).thenAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
        return new ParseQualityRecorder(logRepository, config, new IdGenerator());
    }

    private SkillExecutionLog recordAndCapture(int level, boolean degraded) {
        AiJsonParser.ParsedJson parsed = new AiJsonParser.ParsedJson("{}", level, degraded, false);
        recorder().record(2001L, "REPO_SCOPE_RESOLVE", "deepseek-flash", parsed, false, 120L);
        assertEquals(1, saved.size(), "打开 record-quality 后必须落一行，实际=" + saved.size());
        return saved.get(0);
    }

    @Test
    @DisplayName("P1 ParseQualityRecorder 写出的行必须贴 parse_level_state=APPLIED（修复前红：该列是 NULL）")
    void qualityRowCarriesAppliedState() {
        SkillExecutionLog row = recordAndCapture(2, false);
        assertEquals(2, row.getParseLevel(), "前提：这一行确实带了真级别");
        assertEquals(AiThreeState.APPLIED, row.getParseLevelState(),
                "写者必须自己贴 state：parse_level 有真值却把 parse_level_state 留成 NULL，"
                        + "在库里与「真的不知道」同形，而 V29 的口径是「NULL 只可能是漏写」。"
                        + "实际=" + row.getParseLevelState());
    }

    @Test
    @DisplayName("P2 贴的必须是 APPLIED，不是 UNKNOWN —— 否则漏写被永久伪装成「不知道」")
    void qualityRowMustNotClaimUnknown() {
        SkillExecutionLog row = recordAndCapture(5, true);
        assertNotNull(row.getParseLevelState(), "状态列不许为空（P1 已断，这条断不许填 UNKNOWN）");
        assertEquals(AiThreeState.APPLIED, row.getParseLevelState(),
                "解析链跑过且算出了 L5，这是「已应用」不是「不知道」；"
                        + "补 UNKNOWN 之后再也分不出当时是漏写还是真没结论。实际=" + row.getParseLevelState());
    }
}
