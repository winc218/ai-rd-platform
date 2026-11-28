package com.bank.aird.service.codegen;

import java.util.List;

/**
 * 「改动计划」在生成链路上的作用域（P0-1）。
 *
 * <p>它只表达三件事：<b>这次是出计划</b>（{@link #PLAN}）、<b>这次按确认清单生成</b>
 * （{@link #keep}）、<b>与计划无关</b>（{@link #NONE}，开关关闭或模式B）。</p>
 *
 * <h3>为什么用一个对象而不是给 {@code runOne} 加两个参数</h3>
 * <p>两个 boolean/list 参数可以拼出四种组合，而其中两种是<b>没有意义</b>的
 * （既要计划又要按清单过滤）。用一个 record 只提供三个静态入口，非法组合在类型上就构造不出来。</p>
 *
 * <h3>{@link #NONE} 的语义必须是"什么都不做"</h3>
 * <p>开关关闭时整条链路要与今天逐字一致：不过滤产物（{@code hasKeepPaths()==false}）、
 * 不写计划表、不出现新状态。{@code PlanScopeFilterTest#j03} 与
 * {@code ChangePlanDisabledTest#j01/#j02} 守这一条。</p>
 *
 * @param planOnly  只要清单、不要文件内容
 * @param keepPaths 确认保留的路径（生成时清单外的一律丢弃）；空 = 不过滤
 */
public record ChangePlanScope(boolean planOnly, List<String> keepPaths) {

    /** 紧凑构造器：null → 空表，并做防御性拷贝（调用方之后改原 list 不影响本次判定）。 */
    public ChangePlanScope {
        keepPaths = keepPaths == null ? List.of() : List.copyOf(keepPaths);
    }

    /** 与计划无关（开关关闭 / 模式B / 非计划路径）。<b>关闭态零影响就靠它。</b> */
    public static final ChangePlanScope NONE = new ChangePlanScope(false, List.of());

    /** 本次只出计划，不生成。 */
    public static final ChangePlanScope PLAN = new ChangePlanScope(true, List.of());

    /** 本次按确认后的清单生成（清单外一律丢弃并记账）。 */
    public static ChangePlanScope keep(List<String> keepPaths) {
        return new ChangePlanScope(false, keepPaths);
    }

    /** 是否需要按清单过滤产物。 */
    public boolean hasKeepPaths() {
        return !keepPaths.isEmpty();
    }
}
