package com.bank.aird.service.insights;

import com.bank.aird.dto.insights.StalledGateItemVO;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.insights.AuditHopRow;
import com.bank.aird.repository.insights.IngestRow;
import com.bank.aird.repository.insights.ReqRow;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * M9（报告缺失）与 M10（卡点滞留）的<b>唯一实现</b> —— 二区卡片与巡检 P2/P4 共用。
 *
 * <p><b>为什么必须抽出来</b>：这两个判据既出现在 {@code summary} 的卡片里，
 * 又出现在巡检清单里（P2 报告缺失、P4 卡点长期未确认），两处只差一个时间窗。
 * 若各写一份，迟早出现"卡片说 3 条、巡检说 2 条"——本仓已经反复记录过这种
 * "同一件事两份口径"的代价（{@code CoverageAggregator.java:14-17}）。</p>
 *
 * <p><b>全部是纯静态函数</b>：入参是已经查好的行，不碰仓储、不碰 Spring。
 * 好处是"窗口版"与"无窗口版"只是<b>传什么行</b>的区别，判据本体唯一。</p>
 */
public final class InsightsRows {

    /**
     * M9 的候选状态集合：报告链路上的 ⑥⑦⑧ 与已完成。
     *
     * <p>{@code COMPLETED} 也必须在里面：一个已完成但报告从未绑定的需求，
     * 恰恰是最需要被发现的（它已经"完成"了，却没有任何证据）。</p>
     */
    public static final Set<RequirementStatus> REPORT_CANDIDATE_STATUSES = Set.of(
            RequirementStatus.UNIT_TEST_VERIFYING,
            RequirementStatus.API_CASE_TESTING,
            RequirementStatus.REPORT_GENERATING,
            RequirementStatus.REPORT_PENDING_CONFIRM,
            RequirementStatus.COMPLETED);

    private InsightsRows() {
    }

    /**
     * M9 的结果：两个子计数口径不同，<b>不得压成一个数</b>。
     *
     * @param noReport    一行报告都没有的需求数
     * @param notVerified 有报告，但没有一份"成立且归属已校验"的需求数
     */
    public record ReportGap(long noReport, long notVerified) {

        /** @return 合计（页面只显示合计 + 两个子数，不显示别的衍生指标） */
        public long total() {
            return noReport + notVerified;
        }

        /** @return 是否一切正常（没有任何缺失） */
        public boolean isEmpty() {
            return noReport == 0L && notVerified == 0L;
        }
    }

    /**
     * 判定一批候选需求的报告缺失情况。
     *
     * <p><b>判据</b>：某需求"报告齐备"当且仅当存在一份
     * {@code receiptState ∈ {PASS, FAIL}} <b>且</b> {@code ownership == VERIFIED} 的回执。
     * {@code NOT_VERIFIED} 不算可用：它表示"归属不符/无法校验/解析失败"，
     * 既不判通过也不判失败——把它算成"有报告"等于把不可信的证据当成证据。</p>
     *
     * @param candidates 候选需求（调用方已按计划/阶段筛过）
     * @param ingests    这些需求的全部回执行（可空）
     * @return 两个子计数
     */
    public static ReportGap reportGap(List<ReqRow> candidates, List<IngestRow> ingests) {
        if (candidates == null || candidates.isEmpty()) {
            return new ReportGap(0L, 0L);
        }
        Map<Long, List<IngestRow>> byReq = new LinkedHashMap<>();
        if (ingests != null) {
            for (IngestRow row : ingests) {
                if (row != null && row.requirementId() != null) {
                    byReq.computeIfAbsent(row.requirementId(), k -> new ArrayList<>()).add(row);
                }
            }
        }
        long noReport = 0L;
        long notVerified = 0L;
        for (ReqRow candidate : candidates) {
            List<IngestRow> rows = byReq.get(candidate.id());
            if (rows == null || rows.isEmpty()) {
                noReport++;
                continue;
            }
            boolean usable = rows.stream().anyMatch(InsightsRows::isUsableIngest);
            if (!usable) {
                notVerified++;
            }
        }
        return new ReportGap(noReport, notVerified);
    }

    /**
     * 一条回执是否"可用"（成立且归属已校验）。
     *
     * @param row 回执行
     * @return 可用为 true
     */
    private static boolean isUsableIngest(IngestRow row) {
        if (row.receiptState() == null || row.ownership() == null) {
            return false;
        }
        boolean stateOk = row.receiptState() == com.bank.aird.entity.TestReportIngest.ReceiptState.PASS
                || row.receiptState() == com.bank.aird.entity.TestReportIngest.ReceiptState.FAIL;
        return stateOk && row.ownership() == com.bank.aird.entity.TestReportIngest.Ownership.VERIFIED;
    }

    /**
     * M10 的结果。
     *
     * @param items       超阈值的需求（按等待天数降序，approximate 的排最前）
     * @param undecidable 查不到进入时刻、<b>不猜</b>所以不进清单的条数
     */
    public record StalledGates(List<StalledGateItemVO> items, long undecidable) {
    }

    /**
     * 计算卡点滞留清单（M10 / P4 共用）。
     *
     * <p><b>三种情况，处置各不相同</b>：</p>
     * <ol>
     *   <li><b>查得到进入时刻</b> → 按实际等待天数判阈值，{@code approximate=false}；</li>
     *   <li><b>查不到，但该需求在可查范围内有流转</b> → 说明它进入当前等待状态早于
     *       可查范围（否则一定有一条 {@code stage_to=当前状态} 的记录）。此时
     *       {@code waitedDays=可查范围天数}、{@code approximate=true}，
     *       <b>照样进清单且排最前</b>——最坏的那个不能被丢掉（设计 §9.2 R7 的同一条原则）；</li>
     *   <li><b>查不到，且一条流转都没有</b> → {@code undecidable++}，不进清单。
     *       PRD 明确"不猜"：编一个"已等待 0 天"会把真实风险藏起来，
     *       编一个"已等待 90 天"则是无依据的指控。</li>
     * </ol>
     *
     * @param requirements 候选需求（调用方已按计划/阶段筛过）
     * @param hopsByReq    需求 ID → 该需求的阶段流转行（按时间升序）
     * @param asOf         截至时刻
     * @param stallDays    阈值天数，必须严格大于才算滞留
     * @param lookbackDays 可查范围天数（{@code app.insights.stall-lookback-days}，默认 90）
     * @return 清单与不可判定条数
     */
    public static StalledGates stalledGates(List<ReqRow> requirements,
                                            Map<Long, List<AuditHopRow>> hopsByReq,
                                            Instant asOf,
                                            int stallDays,
                                            int lookbackDays) {
        List<StalledGateItemVO> items = new ArrayList<>();
        long undecidable = 0L;
        if (requirements == null || requirements.isEmpty()) {
            return new StalledGates(List.of(), 0L);
        }
        for (ReqRow req : requirements) {
            RequirementStatus status = req.status();
            if (status == null || !status.isWaitingConfirm()) {
                continue;
            }
            MergedStageEnum stage = status.getStage();
            List<AuditHopRow> hops = hopsByReq == null ? null : hopsByReq.get(req.id());
            Instant enteredAt = null;
            if (hops != null) {
                for (AuditHopRow hop : hops) {
                    if (hop != null && status.name().equals(hop.stageTo()) && hop.createdAt() != null
                            && (enteredAt == null || hop.createdAt().isAfter(enteredAt))) {
                        enteredAt = hop.createdAt();
                    }
                }
            }
            if (enteredAt != null) {
                double waitedDays = InsightsWindow.daysBetween(enteredAt, asOf);
                long waited = (long) Math.floor(waitedDays);
                if (waitedDays > stallDays) {
                    items.add(new StalledGateItemVO(req.id(), req.code(), req.title(),
                            status.name(), status.getLabel(),
                            stage == null ? null : stage.name(), enteredAt, waited, false));
                }
                continue;
            }
            boolean hasAnyHop = hops != null && !hops.isEmpty();
            if (!hasAnyHop) {
                // 一条流转都没有：可能从来没流转过，也可能是审计被清过。不猜。
                undecidable++;
                continue;
            }
            // 有流转但没有一条进到当前等待状态 → 进入时刻早于可查范围，按下界处理
            items.add(new StalledGateItemVO(req.id(), req.code(), req.title(),
                    status.name(), status.getLabel(),
                    stage == null ? null : stage.name(), null, lookbackDays, true));
        }
        items.sort(Comparator
                // 近似值（真实等待只会更长）排最前
                .comparing((StalledGateItemVO it) -> !it.approximate())
                .thenComparing(Comparator.comparingLong(StalledGateItemVO::waitedDays).reversed())
                .thenComparing(StalledGateItemVO::requirementId));
        return new StalledGates(List.copyOf(items), undecidable);
    }

    /**
     * M5 的结果。
     *
     * @param segments 停留段（含未结束段）
     * @param overLong 早于可查范围仍未流转的条数（不进均值，只进尾注）
     */
    public record Dwell(List<InsightsBucketer.DwellSegment> segments, long overLong) {
    }

    /**
     * 计算阶段停留段（M5）。
     *
     * <p><b>算法</b>：把每个需求的审计流转按时间排好，相邻两条之差就是"停在前一条
     * {@code stageTo} 那个阶段"的时长；只统计<b>两端都落在窗口内</b>的段
     * （跨边界的段会被丢弃，这是已知偏差，写进 {@code MetricMetaVO.biasNote}）。</p>
     *
     * <p><b>未结束段必须计入</b>（设计 §9.2 R7）：某需求在某阶段停了 100 天还没动，
     * 它没有"下一跳"，所以上面那个循环算不出它。只统计已闭合段会让最堵的那个正好缺席，
     * 而"哪个阶段最堵"就是这页要回答的问题。</p>
     *
     * @param hopsByReq 需求 ID → 阶段流转行（调用方保证按 createdAt 升序）
     * @param reqById   需求 ID → 需求投影（用于判断是否终态、当前状态是否与最后一跳一致）
     * @param window    时间窗（段的两端都必须落在 [from, to) 内）
     * @param asOf      截至时刻（未结束段按它截断）
     * @param lookbackFrom 可查范围下界；早于它仍无流转的计入 {@code overLong}
     * @return 停留段与超期条数
     */
    public static Dwell dwell(Map<Long, List<AuditHopRow>> hopsByReq,
                              Map<Long, ReqRow> reqById,
                              InsightsWindow window,
                              Instant asOf,
                              Instant lookbackFrom) {
        List<InsightsBucketer.DwellSegment> segments = new ArrayList<>();
        long overLong = 0L;
        if (hopsByReq == null || hopsByReq.isEmpty()) {
            return new Dwell(List.of(), 0L);
        }
        for (Map.Entry<Long, List<AuditHopRow>> entry : hopsByReq.entrySet()) {
            List<AuditHopRow> hops = entry.getValue();
            if (hops == null || hops.isEmpty()) {
                continue;
            }
            for (int i = 0; i + 1 < hops.size(); i++) {
                AuditHopRow prev = hops.get(i);
                AuditHopRow next = hops.get(i + 1);
                if (prev.createdAt() == null || next.createdAt() == null) {
                    continue;
                }
                if (!window.contains(prev.createdAt()) || !window.contains(next.createdAt())) {
                    continue;
                }
                MergedStageEnum stage = stageOf(prev.stageTo());
                if (stage == null) {
                    continue;
                }
                double days = InsightsWindow.daysBetween(prev.createdAt(), next.createdAt());
                segments.add(new InsightsBucketer.DwellSegment(stage.name(), days, false));
            }
            // 未结束段：最后一跳之后就再没动过
            AuditHopRow last = hops.get(hops.size() - 1);
            ReqRow req = reqById == null ? null : reqById.get(entry.getKey());
            if (last.createdAt() == null || req == null || req.status() == null) {
                continue;
            }
            if (req.status().isTerminal() || !req.status().name().equals(last.stageTo())) {
                continue;
            }
            MergedStageEnum stage = stageOf(last.stageTo());
            if (stage == null) {
                continue;
            }
            if (!last.createdAt().isBefore(lookbackFrom)) {
                double days = InsightsWindow.daysBetween(last.createdAt(), asOf);
                segments.add(new InsightsBucketer.DwellSegment(stage.name(), days, true));
            } else {
                // 早于可查范围仍未流转：计入 N，不猜具体值
                overLong++;
            }
        }
        return new Dwell(List.copyOf(segments), overLong);
    }

    /**
     * 需求状态名 → 8 阶段枚举。
     *
     * @param statusName {@link RequirementStatus} 的名字；未知或空返回 null
     * @return 8 阶段枚举；BLOCKED / COMPLETED / TERMINATED 与未知名返回 null
     */
    public static MergedStageEnum stageOf(String statusName) {
        if (statusName == null || statusName.isBlank()) {
            return null;
        }
        try {
            return RequirementStatus.valueOf(statusName).getStage();
        } catch (IllegalArgumentException ex) {
            // 库里可能有历史/手工写入的状态名，认不出就是认不出，不要猜一个阶段出来
            return null;
        }
    }
}
