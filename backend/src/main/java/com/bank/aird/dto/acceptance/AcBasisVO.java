package com.bank.aird.dto.acceptance;

import java.time.Instant;
import java.util.Map;

/**
 * 一条验收依据的展示对象（{@code GET /user-stories/{id}/acs} 的 {@code basis[]} 元素）。设计 §4.7。
 *
 * <p><b>文案全部由后端给</b>：{@link #kindLabel} / {@link #stateLabel} / {@link #stateStatement} /
 * {@link #factLabel} 是唯一真值，前端只做颜色与布局（本仓 {@code frontend} 零测试，
 * 所以任何状态文案落在 .tsx 里都等于没有断言）。</p>
 *
 * <p><b>null 语义</b>：</p>
 * <ul>
 *   <li>{@link #verdictAtRecord} / {@link #verdictNow}：只有系统依据有，人工声明为 null；</li>
 *   <li>{@link #statement} / {@link #refText}：只有人工声明有；</li>
 *   <li>{@link #state} 永不为 null，但<b>不表示"依据为真"</b>——它只说"这条记录还在不在、
 *       结论是否与挂载时相同"（设计 §8.1：平台不判断依据是否为真）。</li>
 * </ul>
 *
 * @param id                依据行主键
 * @param acceptRound       这条依据服务的那一轮验收
 * @param seq               该 AC 内的挂载序号（跨轮单调递增，作废行的序号不重用）
 * @param kind              依据类型枚举名
 * @param kindLabel         依据类型中文名
 * @param factId            事实记录主键（人工声明为 null）
 * @param factLabel         事实记录的一句话标识（人工声明为 null）
 * @param verdictAtRecord   挂载时的结论快照（人工声明为 null）
 * @param verdictNow        该记录当前结论（记录已查不到时为 null）
 * @param state             四态枚举名
 * @param stateLabel        四态中文名
 * @param stateStatement    四态整句说明
 * @param voidedByUnaccept  是否随该轮验收被撤销而失效
 * @param statement         人工声明正文（系统依据为 null）
 * @param refText           人工声明的引用标识
 * @param recordedBy        挂载人 ID
 * @param recordedByName    挂载人姓名
 * @param recordedAt        挂载时间
 */
public record AcBasisVO(
        Long id,
        Integer acceptRound,
        Integer seq,
        String kind,
        String kindLabel,
        Long factId,
        String factLabel,
        Map<String, Object> verdictAtRecord,
        Map<String, Object> verdictNow,
        String state,
        String stateLabel,
        String stateStatement,
        boolean voidedByUnaccept,
        String statement,
        String refText,
        Long recordedBy,
        String recordedByName,
        Instant recordedAt) {
}
