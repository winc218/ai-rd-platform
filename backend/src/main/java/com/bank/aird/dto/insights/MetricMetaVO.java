package com.bank.aird.dto.insights;

/**
 * 单张卡的「口径 / 数据源 / 偏差」元数据 —— <b>AC1 的验收点</b>。
 *
 * <p>每张卡都必须带它，页面上渲染成数字旁边的 ⓘ。少了它，运营看到的就只是一个数字，
 * 无法判断这个数是统计出来的、估出来的、还是拿不到。</p>
 *
 * <p><b>为什么 {@code precision} 是字符串而不是枚举</b>：它要原样出现在页面上
 * （「准」/「偏差」/「算不出」三个中文字），走枚举还得在前端再做一次映射；
 * 而这个字段只有这三个取值，由服务端决定，前端不参与判断。</p>
 *
 * <p><b>字段必须与前端 {@code api/insights.ts} 的 {@code MetricMetaVO} 逐字一致</b>
 * ——T03 冻结 DTO 后，T05 只照类型渲染，不再回来问语义。</p>
 *
 * @param precision     精度档：{@code 准} / {@code 偏差} / {@code 算不出}
 * @param definition    一句话口径，<b>必须含分母定义</b>（"分母 = 本期确认对数"这种）
 * @param sourceTable   数据源表名，例如 {@code skill_execution_log}
 * @param sourceColumns 数据源列，例如 {@code ai_mode, prompt_tokens}（AC1 要求"表.列"可见）
 * @param biasDirection 偏差方向：{@code 偏低} / {@code 偏短} / {@code 偏高}；无偏差为 null
 * @param biasNote      偏差成因一句话；无偏差为 null
 */
public record MetricMetaVO(
        String precision,
        String definition,
        String sourceTable,
        String sourceColumns,
        String biasDirection,
        String biasNote) {

    /** 精度档常量：与页面文案一一对应，避免各处手写中文字符串写歪。 */
    public static final String PRECISE = "准";
    /** 精度档常量：有已知系统性偏差。 */
    public static final String BIASED = "偏差";
    /** 精度档常量：数据不足，算不出。 */
    public static final String UNAVAILABLE = "算不出";

    /**
     * 无偏差口径（{@code precision=准}）。
     *
     * @param definition    口径
     * @param sourceTable   表名
     * @param sourceColumns 列名
     * @return 元数据
     */
    public static MetricMetaVO precise(String definition, String sourceTable, String sourceColumns) {
        return new MetricMetaVO(PRECISE, definition, sourceTable, sourceColumns, null, null);
    }

    /**
     * 有偏差口径。
     *
     * @param definition    口径
     * @param sourceTable   表名
     * @param sourceColumns 列名
     * @param biasDirection 偏差方向（偏低/偏短/偏高）
     * @param biasNote      成因
     * @return 元数据
     */
    public static MetricMetaVO biased(String definition, String sourceTable, String sourceColumns,
                                      String biasDirection, String biasNote) {
        return new MetricMetaVO(BIASED, definition, sourceTable, sourceColumns, biasDirection, biasNote);
    }
}
