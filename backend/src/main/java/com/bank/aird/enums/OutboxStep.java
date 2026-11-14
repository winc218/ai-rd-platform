package com.bank.aird.enums;

/**
 * 发布 outbox 的执行进度（{@code codegen_publish_outbox.step}）。
 *
 * <p>单向前进，不回退：{@code BRANCH_READY} → {@code COMMITTING} → {@code COMMITTED}
 * → {@code MR_PENDING} → {@code MR_CREATED}。回退会让「这一步到底做没做」重新变得不可知。</p>
 *
 * <p><b>{@link #MR_PENDING} 是「代码已进仓、MR 结果未知」的落点。</b>建 MR 也是一次 HTTP，
 * 同样会超时、同样会因为进程重启而中断。少了它，一次失败的建 MR 会让这一行永远停在
 * {@code COMMITTED}：代码在仓库里，页面上没有 review 入口，也没有任何东西会去补建——
 * 用户看到的是一句「已推送分支」，然后就没有然后了。这比失败更糟，失败至少有个红字。</p>
 *
 * <p>判断「做完了」只能看 {@code step == MR_CREATED}，不能看 {@code state}：{@code state}
 * 表达的是「代码已进仓」这个事实，建 MR 的成败不改变它，所以走完全程的行 state 仍是
 * {@code COMMITTED}。</p>
 */
public enum OutboxStep {
    /** 分支已就绪（或确认已存在），尚未开始提交文件。 */
    BRANCH_READY("分支就绪"),
    /** 正在提交文件（或提交结果未知）。 */
    COMMITTING("提交中"),
    /** 提交已确认：拿到了 commit id。 */
    COMMITTED("已提交"),
    /** 提交已确认，MR 即将／已经开始创建，结果未知。 */
    MR_PENDING("待建 MR"),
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
