package com.bank.aird.dto.acceptance;

/**
 * 一条验收依据的入参（{@code PUT /acs/{id}/accept} 的 {@code basis[]} 元素，
 * 与 {@code PUT /acs/{id}/bases} 的 {@code basis[]} 元素同型）。设计 §4.3 / §4.5。
 *
 * <p><b>字段按 kind 互斥</b>：</p>
 * <ul>
 *   <li>{@code REPORT_INGEST} / {@code COMMIT_VERIFY}：{@link #factId} 必填，
 *       {@link #statement} 传了就是 400（系统依据带人工正文＝两种事实混在一行）；</li>
 *   <li>{@code MANUAL}：{@link #statement} 必填，{@link #factId} 传了就是 400。</li>
 * </ul>
 *
 * @param kind      {@code REPORT_INGEST} / {@code COMMIT_VERIFY} / {@code MANUAL}（大小写不敏感，非法值 400）
 * @param factId    被指向的事实记录主键（从选择器点出来，不是人手打的，所以不匹配只可能是 bug/构造请求）
 * @param statement 人工声明正文
 * @param refText   人工声明的可选引用标识（单号 / 会议纪要号 / commit 短号）
 */
public record BasisInput(String kind, Long factId, String statement, String refText) {
}
