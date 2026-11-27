package com.bank.aird.service.insights;

import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.insights.ApprRow;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 纯函数分桶的边界（设计 §7 T02 判据 4 + §9.2 R7）。
 *
 * <p>这个类全部是"分母为 0 / 上期为 0 / 同毫秒并列 / 未结束段"四类边界。
 * 它们共同的特点是：<b>写错不会报错，只会给出一个看起来很合理的数字</b>。</p>
 */
class InsightsBucketerTest {

    private static Instant at(String isoLocal) {
        return OffsetDateTime.parse(isoLocal + "+08:00").toInstant();
    }

    // ==================== 分母为 0 ====================

    @Test
    @DisplayName("pairs==0 → rate==null（不是 0.0、不是 1.0）")
    void firstPassRateIsNullWhenNoPairs() {
        assertNull(InsightsBucketer.firstPassRate(0L, 0L),
                "本期没有确认记录时必须返回 null：页面会显示「本期无确认记录」，"
                        + "而 0% 会让需求管理员去追责（AC3）");
        assertEquals(0.0, InsightsBucketer.firstPassRate(0L, 3L), 1e-9,
                "有记录但全部被打回过 → 真的是 0%，这里必须给 0.0 而不是 null");
        assertEquals(0.75, InsightsBucketer.firstPassRate(3L, 4L), 1e-9);
        assertEquals(1.0, InsightsBucketer.firstPassRate(4L, 4L), 1e-9);
    }

    @Test
    @DisplayName("mean：空集返回 null；null 元素被忽略而不是当成 0")
    void meanIgnoresNullsAndEmpty() {
        assertNull(InsightsBucketer.mean(List.of()));
        assertNull(InsightsBucketer.mean(null));
        assertEquals(2.0, InsightsBucketer.mean(Arrays.asList(1.0, null, 3.0)), 1e-9,
                "null 若被当成 0，均值会从 2.0 变成 1.33 —— 少一半的量级，而页面上看不出来");
        assertNull(InsightsBucketer.meanOfInts(List.of()),
                "延迟样本全为 null（未完成的执行）时必须 null，不能 0 秒");
        assertEquals(1500.0, InsightsBucketer.meanOfInts(Arrays.asList(1000, 2000, null)), 1e-9);
    }

    // ==================== 上期为 0 ====================

    @Test
    @DisplayName("prev==0 && cur>0 → deltaText.equals(\"较上期 新增\")（AC12，禁止 +∞% / +300%）")
    void deltaTextUsesXinZengWhenPreviousIsZero() {
        assertEquals("较上期 新增", InsightsBucketer.deltaText(3L, 0L),
                "上期为 0 时只能说「新增」，不能给百分比");
        assertEquals("较上期 0", InsightsBucketer.deltaText(0L, 0L));
        assertEquals("较上期 +3", InsightsBucketer.deltaText(5L, 2L));
        assertEquals("较上期 \u22123", InsightsBucketer.deltaText(1L, 4L),
                "负号必须是 U+2212 真减号，不是连字符");
        assertNull(InsightsBucketer.deltaText(null, 5L), "本期空态不显示环比");
        assertNull(InsightsBucketer.deltaText(5L, null), "无上期数据不显示环比");
    }

    @Test
    @DisplayName("deltaNumberText：天数环比保留 1 位小数并带单位；上期为 0 时同样是「新增」")
    void deltaNumberTextFormatsWithUnit() {
        assertEquals("较上期 \u22121.3 天", InsightsBucketer.deltaNumberText(1.7, 3.0, "天"));
        assertEquals("较上期 +0.5 天", InsightsBucketer.deltaNumberText(2.5, 2.0, "天"));
        assertEquals("较上期 0 天", InsightsBucketer.deltaNumberText(2.0, 2.0, "天"));
        assertEquals("较上期 新增", InsightsBucketer.deltaNumberText(4.0, 0.0, "天"));
        assertNull(InsightsBucketer.deltaNumberText(null, 1.0, "天"));
        assertNull(InsightsBucketer.deltaNumberText(1.0, null, "天"));
    }

    @Test
    @DisplayName("oneDecimal：3.0 → \"3\"（不留 .0）、1.25 → \"1.3\"（四舍五入）")
    void oneDecimalTrimsTrailingZero() {
        assertEquals("3", InsightsBucketer.oneDecimal(3.0));
        assertEquals("1.3", InsightsBucketer.oneDecimal(1.25));
        assertEquals("1.3", InsightsBucketer.oneDecimal(1.34));
        assertEquals("0", InsightsBucketer.oneDecimal(0.0));
    }

    // ==================== 同毫秒 id 兜底 ====================

    @Test
    @DisplayName("同 operateTime 两条 APPROVE → 选 id 较小者（雪花单调递增 = 先发生）")
    void sameOperateTimePicksSmallerId() {
        Instant same = at("2026-11-26T09:00:00.000");
        ApprRow later = new ApprRow(1L, "SPEC_REVIEW", StageAction.APPROVE, same, 200L, null, null);
        ApprRow earlier = new ApprRow(1L, "SPEC_REVIEW", StageAction.APPROVE, same, 100L, null, null);

        // 故意把 id 大的排在前面：只按时间排序时"最早一条"会退化成"先遍历到的那条"
        Map<Long, ApprRow> earliest = InsightsBucketer.earliestByRequirement(List.of(later, earlier));

        assertEquals(100L, earliest.get(1L).id(),
                "同毫秒必须用 id 兜底取小者；否则同一份数据两次刷新会挑到不同行，"
                        + "一次通过率随机跳（StageApprovalRepository.java:20-24 的实测事故）");
    }

    @Test
    @DisplayName("时间不同时按时间取最早，id 不参与")
    void earlierByTimeWinsRegardlessOfId() {
        ApprRow earlierTime = new ApprRow(7L, "SPEC_REVIEW", StageAction.APPROVE,
                at("2026-11-20T09:00:00"), 900L, null, null);
        ApprRow laterTime = new ApprRow(7L, "SPEC_REVIEW", StageAction.APPROVE,
                at("2026-11-21T09:00:00"), 100L, null, null);

        assertEquals(900L, InsightsBucketer.earliestByRequirement(List.of(laterTime, earlierTime))
                        .get(7L).id(),
                "时间差 1 天时 id 不参与判定；若这里取到 100 说明比较方向写反了");
    }

    @Test
    @DisplayName("earliestByRequirement：每个需求各取自己最早的一条")
    void earliestIsPerRequirement() {
        ApprRow a1 = new ApprRow(1L, "SPEC_REVIEW", StageAction.APPROVE,
                at("2026-11-20T09:00:00"), 10L, null, null);
        ApprRow a2 = new ApprRow(1L, "SPEC_REVIEW", StageAction.APPROVE,
                at("2026-11-22T09:00:00"), 20L, null, null);
        ApprRow b1 = new ApprRow(2L, "SPEC_REVIEW", StageAction.APPROVE,
                at("2026-11-18T09:00:00"), 30L, null, null);

        Map<Long, ApprRow> earliest = InsightsBucketer.earliestByRequirement(List.of(a1, a2, b1));
        assertEquals(2, earliest.size());
        assertEquals(10L, earliest.get(1L).id());
        assertEquals(30L, earliest.get(2L).id());
    }

    // ==================== 阶段停留 Top-N ====================

    @Test
    @DisplayName("未结束段必须计入：某阶段已停 100 天仍未流转 → 必须进 Top3（R7）")
    void openSegmentOfHundredDaysMustAppearInTop() {
        List<InsightsBucketer.DwellSegment> segments = new ArrayList<>();
        // 两个已经快速闭合的阶段
        segments.add(new InsightsBucketer.DwellSegment("REQUIREMENT_REVIEW", 0.5, false));
        segments.add(new InsightsBucketer.DwellSegment("SPEC_REVIEW", 1.0, false));
        segments.add(new InsightsBucketer.DwellSegment("FEATURE_STORY", 2.0, false));
        // 一个还卡着没动的（最堵的那个）
        segments.add(new InsightsBucketer.DwellSegment("CODE_GEN_REVIEW", 100.0, true));

        List<InsightsBucketer.DwellStat> top = InsightsBucketer.dwellTop(segments, 3);

        assertEquals(3, top.size());
        assertEquals("CODE_GEN_REVIEW", top.get(0).stage(),
                "只统计已闭合段会让最堵的那个恰好缺席（它在等，所以没有闭合的停留段）——"
                        + "那正好背离本页要回答的问题（设计 §9.2 R7）");
        assertEquals(100.0, top.get(0).avgDays(), 1e-9);
        assertEquals(1L, top.get(0).openSegments(), "未结束段数要单独给出，页面据此说明「含 N 条仍在停留」");
        assertEquals(1L, top.get(0).sampleSize());
    }

    @Test
    @DisplayName("同一阶段的多段取平均；已闭合段不计入 openSegments")
    void dwellAveragesPerStage() {
        List<InsightsBucketer.DwellSegment> segments = List.of(
                new InsightsBucketer.DwellSegment("SPEC_REVIEW", 2.0, false),
                new InsightsBucketer.DwellSegment("SPEC_REVIEW", 4.0, true),
                new InsightsBucketer.DwellSegment("SPEC_REVIEW", 6.0, false));

        List<InsightsBucketer.DwellStat> top = InsightsBucketer.dwellTop(segments, 3);
        assertEquals(1, top.size());
        assertEquals(4.0, top.get(0).avgDays(), 1e-9, "均值含未结束段；3 段 (2+4+6)/3");
        assertEquals(3L, top.get(0).sampleSize());
        assertEquals(1L, top.get(0).openSegments());
    }

    @Test
    @DisplayName("dwellTop 空集与 limit<=0 返回空列表（不抛异常、不返回 null）")
    void dwellTopHandlesEmpty() {
        assertTrue(InsightsBucketer.dwellTop(List.of(), 3).isEmpty());
        assertTrue(InsightsBucketer.dwellTop(null, 3).isEmpty());
        assertTrue(InsightsBucketer.dwellTop(
                List.of(new InsightsBucketer.DwellSegment("SPEC_REVIEW", 1.0, false)), 0).isEmpty());
    }

    @Test
    @DisplayName("Top-N 排序稳定：平均天数相同按阶段名升序（同一份数据两次请求顺序一致）")
    void dwellTopIsDeterministicOnTies() {
        List<InsightsBucketer.DwellSegment> segments = List.of(
                new InsightsBucketer.DwellSegment("TEST_REPORT", 5.0, false),
                new InsightsBucketer.DwellSegment("FEATURE_STORY", 5.0, false));
        assertEquals("FEATURE_STORY", InsightsBucketer.dwellTop(segments, 2).get(0).stage());
        assertEquals("FEATURE_STORY", InsightsBucketer.dwellTop(
                List.of(segments.get(1), segments.get(0)), 2).get(0).stage());
    }

    // ==================== topN ====================

    @Test
    @DisplayName("topN：按 ranking 从大到小取前 N（传自然序即可，不需要调用方 reversed）")
    void topNTruncates() {
        List<Integer> values = List.of(5, 1, 9, 3);
        assertEquals(List.of(9, 5), InsightsBucketer.topN(values, Integer::compareTo, 2),
                "topN 语义是「越大越靠前」；若取到 [1,3] 说明没反转，"
                        + "页面上「已等待最久 Top5」会变成「已等待最短 Top5」");
        assertEquals(4, InsightsBucketer.topN(values, Integer::compareTo, 10).size());
        assertTrue(InsightsBucketer.topN(List.of(), Integer::compareTo, 2).isEmpty());
    }

    // ==================== 日桶（北京时间） ====================

    @Test
    @DisplayName("bucketByDay 按北京时间切日：UTC 11-26 16:30 属于北京 11-27")
    void bucketByDayUsesBeijingDayBoundary() {
        Map<LocalDate, Long> buckets = InsightsBucketer.bucketByDay(List.of(
                Instant.parse("2026-11-26T15:59:59Z"),  // 北京 11-26 23:59:59
                Instant.parse("2026-11-26T16:30:00Z"),  // 北京 11-27 00:30
                Instant.parse("2026-11-27T01:00:00Z"))); // 北京 11-27 09:00

        assertEquals(1L, buckets.get(LocalDate.of(2026, 11, 26)));
        assertEquals(2L, buckets.get(LocalDate.of(2026, 11, 27)),
                "UTC 16:00 之后要落到下一个北京日；若两条都算到 11-26 说明用的是 UTC 日界");
    }
}
