package com.bank.aird.enums;

/**
 * 生成任务状态机（{@code generation_task.state}）。
 *
 * <p>只允许 PENDING → RUNNING → (SUCCESS | FAILED)；FAILED 经 retry 生成<b>新</b>任务，不复用旧任务。</p>
 */
public enum GenerationState {
    PENDING("待执行"),
    RUNNING("生成中"),
    SUCCESS("已完成"),
    FAILED("失败");

    private final String label;

    GenerationState(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
