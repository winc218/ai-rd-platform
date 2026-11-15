package com.bank.aird.service.parse;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.AiParseConfig;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.repository.SkillExecutionLogRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 重试率的分母不能把「不知道」算成「没重试」。
 *
 * <p><b>缺陷机制</b>：{@code ParseQualityRecorder:105} 已经用
 * {@code .filter(r -> r.getParseLevel() != null)} 把非解析行排除出分母了，看起来是对的。
 * 但同一批解析行里，{@code retried} 一旦变成三态（V29 把列改成可空），
 * {@code Boolean.TRUE.equals(r.getRetried())} 会把 {@code retried=null} 的行算成「没重试」——
 * <b>它们还在分母里</b>，分子不加。结果是重试率被系统性拉低，而且拉低幅度取决于有多少行漏写，
 * 这个数在界面上看不出来。</p>
 *
 * <p>所以统计口径要拆三列：{@code retriedKnown} / {@code retriedTrue} / {@code retriedUnknown}，
 * 比率只在 <b>known</b> 里算。{@code retryRatio} 保留原名字但分母换成 known ——
 * 名字不变、语义收窄，比新增一个 {@code retryRatioOfKnown} 更难被误用。</p>
 *
 * <p>四条断言都用同一批行，只改 {@code retried} 的取值形态，逼实现必须真的区分三态。</p>
 */
class ParseQualityRecorderRetriedTriStateTest {

    private final SkillExecutionLogRepository logRepository = mock(SkillExecutionLogRepository.class);

    private ParseQualityRecorder recorderWith(List<SkillExecutionLog> rows) {
        when(logRepository.findAll()).thenReturn(rows);
        return new ParseQualityRecorder(logRepository, mock(AiParseConfig.class), new IdGenerator());
    }

    private static SkillExecutionLog parsedRow(int level, Boolean retried) {
        SkillExecutionLog r = new SkillExecutionLog();
        r.setStage("S");
        r.setParseLevel(level);
        r.setRetried(retried);
        r.setDegraded(level >= 3);
        return r;
    }

    @Test
    @DisplayName("Q1 retried=null 的行必须计入 unknown，且不进入重试率分母")
    void unknownRetriedExcludedFromDenominator() {
        List<SkillExecutionLog> rows = List.of(
                parsedRow(1, Boolean.FALSE),   // 知道、没重试
                parsedRow(2, Boolean.FALSE),   // 知道、没重试
                parsedRow(4, null));           // 不知道

        ParseQualityRecorder.QualityStats stats = recorderWith(rows).stats("S");

        assertEquals(3, stats.total(), "total 是解析行总数，不受 retried 三态影响");
        assertEquals(2, stats.retriedKnown(), "只有两行知道 retried，实际=" + stats.retriedKnown());
        assertEquals(0, stats.retriedTrue(), "没有一行真重试过");
        assertEquals(1, stats.retriedUnknown(), "一行不知道，实际=" + stats.retriedUnknown());
        assertEquals(0.0, stats.retryRatio(), 1e-9,
                "重试率分母必须是 2（known），不是 3：把 null 算进分母会把比率系统性拉低");
    }

    @Test
    @DisplayName("Q2 比率只在 known 里算：1 真 / 1 假 / 1 未知 → 0.5，不是 0.333")
    void ratioComputedOverKnownOnly() {
        List<SkillExecutionLog> rows = List.of(
                parsedRow(5, Boolean.TRUE),
                parsedRow(1, Boolean.FALSE),
                parsedRow(3, null));

        ParseQualityRecorder.QualityStats stats = recorderWith(rows).stats("S");

        assertEquals(1, stats.retriedTrue());
        assertEquals(1, stats.retriedKnown() - stats.retriedTrue() - 0,
                "known 2 行里只有 1 行是 true");
        assertEquals(1, stats.retriedUnknown());
        assertEquals(0.5, stats.retryRatio(), 1e-9,
                "1/2 = 0.5；按 3 行算会得出 0.333，那是被未知行稀释后的假数");
    }

    @Test
    @DisplayName("Q3 全部 unknown 时比率是 0 但 known 也是 0 —— 不许报成「重试率 0%」这种假的好消息")
    void allUnknownYieldsZeroKnown() {
        List<SkillExecutionLog> rows = List.of(parsedRow(1, null), parsedRow(2, null));

        ParseQualityRecorder.QualityStats stats = recorderWith(rows).stats("S");
        assertEquals(0, stats.retriedKnown(),
                "全未知时 known=0：读它的人必须先看 known 再看比率");
        assertEquals(2, stats.retriedUnknown());
        assertEquals(0.0, stats.retryRatio(), 1e-9, "known=0 时比率只能是 0，不能是 NaN");
    }

    @Test
    @DisplayName("Q4 parseLevel 为空的非解析行仍被排除在 total 外——V29 不能放宽这条")
    void nonParseRowsStillExcluded() {
        List<SkillExecutionLog> rows = List.of(
                parsedRow(1, Boolean.FALSE),
                parsedRow2WithoutLevel());

        ParseQualityRecorder.QualityStats stats = recorderWith(rows).stats("S");
        assertEquals(1, stats.total(),
                "parse_level 为 null 的行不属于解析统计（②⑪ 纯 Markdown 没有解析链）");
        assertNull(rows.get(1).getParseLevel());
    }

    private static SkillExecutionLog parsedRow2WithoutLevel() {
        SkillExecutionLog r = new SkillExecutionLog();
        r.setStage("S");
        r.setParseLevel(null);
        return r;
    }
}
