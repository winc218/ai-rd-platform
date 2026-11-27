package com.bank.aird.dto.insights;

/**
 * 一条生效阈值。
 *
 * <p><b>{@code configKey} 与 {@code configKeyNote} 是两个字段，不是一个</b>：
 * 这个 record 的全部意义是"这条规则现在是多少、去改哪个键"。
 * P2（报告缺失）与 P7（认领异常）是<b>状态类</b>判据，<b>根本没有可调阈值</b>。
 * 早先版本把一句中文说明「（无阈值·按当前状态实时判定）」塞进 {@code configKey}，
 * 那是典型的一个字段承担两件事：机器读到它没法判断"到底有没有键"，
 * 人读到它也会以为那是个能改的配置名。所以拆开：</p>
 * <ul>
 *   <li>{@code configKey == null} → <b>可判的事实</b>：这项没有配置键；</li>
 *   <li>{@code configKeyNote != null} → 给人看的说明，前端原样展示。</li>
 * </ul>
 *
 * <p>同理 {@code unit}：P2/P7 用 {@code null}，不用 {@code "—"}。
 * 破折号是<b>渲染结果</b>，不该存在于数据里——前端拿到 null 自己决定画什么。</p>
 *
 * @param code             P1..P7
 * @param label            中文名（如「未认领超时」）
 * @param value            数值；无阈值时为 0（配合 {@code configKey == null} 判断）
 * @param unit             单位：{@code 天} / {@code 分钟}；状态类判据为 null
 * @param configKey        配置键，例如 {@code app.insights.patrol.claim-timeout-days}；
 *                         <b>状态类判据为 null</b>
 * @param configKeyNote    无配置键时的说明；有键时为 null
 * @param crossCheckKey    有耦合时的对齐目标，例如 {@code app.claim.remind-days}；无耦合为 null
 * @param crossCheckValue  对方当前生效值（便于肉眼比对）；无耦合为 null
 */
public record ThresholdVO(
        String code,
        String label,
        long value,
        String unit,
        String configKey,
        String configKeyNote,
        String crossCheckKey,
        Long crossCheckValue) {
}
