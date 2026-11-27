package com.bank.aird.dto.insights;

/**
 * 计数卡（新建数 / 完成数 / 在办存量 / 打回升级…）。
 *
 * <p><b>{@code value == null} 表示"没有数据"，不是 0。</b>这个区分是本轮反复强调的那条：
 * 页面在 {@code value == null} 时只渲染 {@code emptyText}，不渲染任何数字、不画 0。
 * 一个真实的 0（"本期确实新建了 0 个"）与"本期没有数据"在业务上不同，
 * 但产品选择两者都用空态文案表达（PRD §4.3），所以这里不额外给 0 的标记。</p>
 *
 * @param value     本期值；null = 空态
 * @param previous  上期同谓词的值；null = 无上期数据（不显示环比）
 * @param deltaText 服务端算好的环比中文短句（「较上期 +3」/「较上期 新增」）；
 *                  null = 不显示（快照指标，如"在办存量"）
 * @param emptyText 空态文案（如「近 30 天无新建需求」）
 * @param meta      口径元数据
 */
public record CountCardVO(
        Long value,
        Long previous,
        String deltaText,
        String emptyText,
        MetricMetaVO meta) {
}
