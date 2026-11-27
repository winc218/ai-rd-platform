package com.bank.aird.dto.insights;

import java.util.List;

/**
 * 二区：卡点与质量（<b>维度固定「8 阶段 · 需求级」</b>）。
 *
 * <p><b>{@code dimensionLabel} 必须在页面可见文本里，不可折叠</b>（PRD §4.4 硬约束 1）。
 * 三区是"11 Skill 阶段 · 调用级"，两区的分母完全不同（需求数 vs 调用次数）。
 * 一旦这两个标签被折叠或省略，读者会把"5 个需求里 4 个一次通过"和
 * "4200 次调用里 4199 次成功"当成同类指标比较——这是本页最容易犯的误读。</p>
 *
 * @param dimensionLabel  维度标签，固定「8 阶段 · 需求级」
 * @param firstPassByStage M6 一次通过率，固定 4 行（①③④⑧），按 order 升序
 * @param dwellTop3       M5 阶段停留 Top3
 * @param dwellNote       M5 的尾注：「含 N 条仍在停留中的段；另有 M 条超 90 天未流转未计入」
 * @param escalation      M7 打回升级
 * @param blocks          M8 阻断未处置（快照）
 * @param reportMissing   M9 报告缺失
 * @param stalledGates    M10 卡点滞留清单
 */
public record StageQualityVO(
        String dimensionLabel,
        List<FirstPassRowVO> firstPassByStage,
        List<DwellRowVO> dwellTop3,
        String dwellNote,
        EscalationVO escalation,
        BlocksVO blocks,
        ReportMissingVO reportMissing,
        StalledGatesVO stalledGates) {

    /** 二区维度标签常量（页面文本用它，别处不许再写一遍中文字符串）。 */
    public static final String DIMENSION_LABEL = "8 阶段 · 需求级";

    /**
     * M7 打回升级：「连续打回达上限、需人工介入」的留痕。
     *
     * @param total         本期升级总数
     * @param unresponded   其中尚未人工响应的
     * @param previousTotal 上期总数（环比用）
     * @param deltaText     环比短句
     * @param emptyText     空态文案
     * @param meta          口径元数据
     */
    public record EscalationVO(
            Long total,
            Long unresponded,
            Long previousTotal,
            String deltaText,
            String emptyText,
            MetricMetaVO meta) {
    }

    /**
     * M8 阻断未处置（快照，无环比）。
     *
     * @param openCount 未处置阻断数（{@code action is null}）
     * @param emptyText 空态文案
     * @param meta      口径元数据
     */
    public record BlocksVO(Long openCount, String emptyText, MetricMetaVO meta) {
    }

    /**
     * M9 报告缺失。
     *
     * <p><b>两个子计数口径不同，不得压成一个数</b>：{@code noReport} 是"一行报告都没有"，
     * {@code notVerified} 是"有报告但全都不成立（归属不符/解析失败/未通过）"。
     * 前者要找上传人，后者要看报告本身——处置路径不同。</p>
     *
     * @param total         合计 = noReport + notVerified
     * @param noReport      一份报告都没有的需求数
     * @param notVerified   有报告但没有一份可用的需求数
     * @param previousTotal 上期合计
     * @param deltaText     环比短句
     * @param emptyText     空态文案（「所有在途需求报告齐备」）
     * @param meta          口径元数据
     */
    public record ReportMissingVO(
            Long total,
            Long noReport,
            Long notVerified,
            Long previousTotal,
            String deltaText,
            String emptyText,
            MetricMetaVO meta) {
    }

    /**
     * M10 卡点滞留清单。
     *
     * @param items      超阈值的需求（按等待天数降序）
     * @param undecidable 查不到进入时刻、<b>不猜</b>所以不进清单的条数（PRD 明确要求单独披露）
     * @param meta       口径元数据
     */
    public record StalledGatesVO(List<StalledGateItemVO> items, Long undecidable, MetricMetaVO meta) {
    }
}
