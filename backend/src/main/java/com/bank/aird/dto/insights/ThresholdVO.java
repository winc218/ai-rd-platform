package com.bank.aird.dto.insights;

/**
 * 一条生效阈值。
 *
 * <p><b>{@code configKey} 是给运维的</b>：页面上要让人能直接看到"这条规则现在是几天、改哪个键"，
 * 否则巡检报出来的东西没人能调。{@code crossCheckKey/Value} 专门解决"两个功能对同一件事有两套阈值"
 * 的信任问题（P1 与 {@code app.claim.remind-days}）。</p>
 *
 * @param code             P1..P7
 * @param label            中文名（如「未认领超时」）
 * @param value            数值
 * @param unit             单位：{@code 天} / {@code 分钟}
 * @param configKey        配置键，例如 {@code app.insights.patrol.claim-timeout-days}
 * @param crossCheckKey    有耦合时的对齐目标，例如 {@code app.claim.remind-days}；无耦合为 null
 * @param crossCheckValue  对方当前生效值（便于肉眼比对）；无耦合为 null
 */
public record ThresholdVO(
        String code,
        String label,
        long value,
        String unit,
        String configKey,
        String crossCheckKey,
        Long crossCheckValue) {
}
