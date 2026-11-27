package com.bank.aird.dto.insights;

import java.time.Instant;

/**
 * 时间窗（服务端已按北京时间换算成 {@link Instant}）。
 *
 * <p><b>前端不许自己算日界</b>：这五个时刻全部由 {@code InsightsWindow} 给出，
 * 页面上"日界按北京时间(UTC+8)"那句话的时区名也从 {@link #zoneLabel} 取。
 * 一旦前端自己 {@code new Date()} 切日，同一页会出现两种日界。</p>
 *
 * @param windowDays       归一后的窗口天数（7 / 30 / 90）
 * @param fromInclusive    窗口下界（含）
 * @param toExclusive      窗口上界（不含）
 * @param prevFromInclusive 上一窗口下界（含）
 * @param prevToExclusive   上一窗口上界（不含）
 * @param zoneLabel         日界时区标签，固定 {@code Asia/Shanghai}
 */
public record InsightsWindowVO(
        int windowDays,
        Instant fromInclusive,
        Instant toExclusive,
        Instant prevFromInclusive,
        Instant prevToExclusive,
        String zoneLabel) {

    /**
     * 从窗口值对象构造对外 VO。
     *
     * @param window 服务内部的时间窗
     * @return 对外 VO
     */
    public static InsightsWindowVO of(com.bank.aird.service.insights.InsightsWindow window) {
        return new InsightsWindowVO(window.windowDays(), window.fromInclusive(), window.toExclusive(),
                window.prevFromInclusive(), window.prevToExclusive(), window.zoneLabel());
    }
}
