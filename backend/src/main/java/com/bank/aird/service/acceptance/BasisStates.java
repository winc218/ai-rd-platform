package com.bank.aird.service.acceptance;

import com.bank.aird.enums.BasisKind;
import com.bank.aird.enums.BasisState;

/**
 * 依据行四态判定内核：<b>纯静态、零 Spring 依赖、无 I/O</b>。
 *
 * <p>输入只有三件事：这条依据是什么类型、它指向的事实记录还在不在、该记录<b>当前</b>的结论
 * 是否与挂载时的快照相同。三者都由调用方（{@code AcBasisService}）取好再传进来，
 * 于是"依据失效 ≠ 验收失效"这条性质可以脱离容器单独断言。</p>
 *
 * <p><b>比较结论时必须逐字段比，不比较 JSON 字符串</b>（设计 §2.1 第四段）：
 * 字符串比较会被字段顺序与时间格式变化打挂，从而把"结论没变"误报成"结论变了"。
 * 因此本类只接受一个已经算好的布尔值，把"怎么比"留在唯一一处（{@code BasisFacts}）。</p>
 */
public final class BasisStates {

    private BasisStates() {
    }

    /**
     * 判定一条依据行的状态。
     *
     * @param kind                  依据类型（null 视为人工声明以外的异常输入，交由数据断言拦）
     * @param factFound             指向的事实记录是否仍存在（MANUAL 一律传 false 即可，不看它）
     * @param verdictEqualsSnapshot 当前结论是否与挂载时快照逐字段相等（MANUAL 传 false 即可）
     * @return 四态之一，永不为 null
     */
    public static BasisState classify(BasisKind kind, boolean factFound, boolean verdictEqualsSnapshot) {
        if (kind == null || !kind.isFactual()) {
            // MANUAL（或脏数据）都归到人工声明：平台对这条依据没有任何可核验的东西，
            // 不能因为 factFound 恰好为 false 就显示"依据记录已不存在"——那会平白制造一条假警报。
            return BasisState.MANUAL_STATEMENT;
        }
        if (!factFound) {
            return BasisState.FACT_VANISHED;
        }
        return verdictEqualsSnapshot ? BasisState.FACT_MATCHED : BasisState.FACT_CHANGED;
    }
}
