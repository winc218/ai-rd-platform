package com.bank.aird.enums;

/**
 * 连续打回升级级别（{@code stage_approval.escalation_level} 快照）。
 *
 * <p>语义见系统设计 §2.7 / 附录 B：实时按「自上次通过以来的连续打回次数」计算，
 * 达上限后强制人工介入（{@link RejectTarget#REGENERATE} 被拒）。</p>
 */
public enum EscalationLevel {
    /** 正常。 */
    NONE("正常"),
    /** 预警：连续打回已达预警线，再打回一次将禁止 AI 重生成。 */
    WARN("打回预警"),
    /** 强制人工：连续打回达上限，后续只允许「转人工编辑 / 退回上一节点」。 */
    FORCED_MANUAL("强制人工介入");

    private final String label;

    EscalationLevel(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
