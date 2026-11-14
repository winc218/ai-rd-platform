package com.bank.aird.enums;

/**
 * 发布 outbox 的执行进度（{@code codegen_publish_outbox.step}）。
 *
 * <p>单向前进，不回退：{@code BRANCH_READY} → {@code COMMITTING} → {@code COMMITTED}
 * → {@code MR_CREATED}。回退会让「这一步到底做没做」重新变得不可知。</p>
 */
public enum OutboxStep {
    /** 分支已就绪（或确认已存在），尚未开始提交文件。 */
    BRANCH_READY("分支就绪"),
    /** 正在提交文件（或提交结果未知）。 */
    COMMITTING("提交中"),
    /** 提交已确认：拿到了 commit id。 */
    COMMITTED("已提交"),
    /** MR 已创建。 */
    MR_CREATED("已建 MR");

    private final String label;

    OutboxStep(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
