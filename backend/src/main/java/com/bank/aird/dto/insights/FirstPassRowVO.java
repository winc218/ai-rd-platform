package com.bank.aird.dto.insights;

/**
 * 一次通过率的一行（M6，固定 4 行：①③④⑧）。
 *
 * <p><b>分母是"需求数"不是"动作数"</b>：{@code pairs} 是本期在该阶段被确认过的需求数
 * （同一需求多次 APPROVE 只算一次，取最早那条）。{@code firstPass} 是其中
 * "在此之前从未被打回过"的数量。</p>
 *
 * @param stage     阶段名（{@code MergedStageEnum} 名）
 * @param label     中文名（「需求评审」）
 * @param order     阶段序号 1..8（页面按它排序，不从 map 顺序取）
 * @param rate      0..1；{@code pairs == 0} 时 <b>null</b>（不是 0.0，不是 1.0 —— AC3）
 * @param firstPass 分子
 * @param pairs     分母（页面显示 {@code n=N}）
 * @param emptyText 分母为 0 时的文案（「本期无确认记录」）
 * @param meta      口径元数据
 */
public record FirstPassRowVO(
        String stage,
        String label,
        int order,
        Double rate,
        Long firstPass,
        Long pairs,
        String emptyText,
        MetricMetaVO meta) {
}
