package com.bank.aird.ai;

/**
 * 门面返回：产物 + 留痕元数据 + 解析可信度。
 *
 * @param value             产物本体
 * @param meta              留痕元数据（模式/模型/耗时/token）
 * @param needsHumanConfirm 解析链判定「需人工确认」（L4/L5 命中）；真实模式下调用方须 fail-closed
 *                          （不得沿用解析前对象假装成功）
 * @param parseLevel        解析命中级别 L1~L5（无解析链参与时为 0）
 * @param <T>               产物类型
 */
public record AiResult<T>(T value, AiRunMeta meta, boolean needsHumanConfirm, int parseLevel) {

    public static <T> AiResult<T> of(T value, AiRunMeta meta) {
        return new AiResult<>(value, meta, false, 0);
    }

    /** 本次是否走真实模型。 */
    public boolean isReal() {
        return meta != null && meta.mode() == AiMode.REAL;
    }
}
