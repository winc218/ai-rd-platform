package com.bank.aird.service;

import java.util.Objects;
import java.util.OptionalDouble;

/**
 * 覆盖率的采集态样本：三态里的「读到数值」与「读不到」在类型上分开。
 *
 * <p><b>为什么需要这个类型</b>：原来 {@code PipelineService} 用 {@code double} 传覆盖率，
 * 无采样时落 {@code 0.0}。{@code double} 没法区分「测了是 0」和「没测」，
 * 于是下游只能把两种情况显示成同一个数——页面就把「没测」写成了「实测 0%」。</p>
 *
 * <p><b>为什么不直接用 {@code Double}（null 表示未采集）</b>：null 在传递链上会被当成
 * 「忘了赋值」而被随手兜底成默认值，这个仓库里已经栽过一次（{@code p0Open} 恒 0）。
 * 用一个显式类型，读不到就是 {@code notCollected()}，想兜底必须先写出来，看得见。</p>
 */
public record CoverageSample(boolean collected, double percent) {

    public CoverageSample {
        Objects.requireNonNull(percent, "percent");
        if (!collected && percent != 0.0) {
            throw new IllegalArgumentException("未采集的样本不得携带数值：" + percent);
        }
        if (collected && (percent < 0.0 || percent > 100.0)) {
            throw new IllegalArgumentException("覆盖率必须在 0–100 之间：" + percent);
        }
    }

    /** 采集到数值（含真实的 0%）。 */
    public static CoverageSample of(double percent) {
        return new CoverageSample(true, percent);
    }

    /** 没有采集到——不是 0，是「不知道」。 */
    public static CoverageSample notCollected() {
        return new CoverageSample(false, 0.0);
    }

    /** 采集到就返回数值，没采集到返回空——调用方据此决定走哪一态，而不是拿 0 当默认。 */
    public OptionalDouble value() {
        return collected ? OptionalDouble.of(percent) : OptionalDouble.empty();
    }
}
