package com.bank.aird.enums;

/**
 * 代码生成任务状态（对齐 07 §2.3 / §3 状态机）。
 *
 * <p>模式A：PENDING → MODE_SELECTED → GENERATING → GENERATED → PUSHED → MR_CREATED → REVIEWING；
 * 模式B：MODE_SELECTED → BLOCKED → WAIT_REGISTER → WAIT_MANUAL_CONFIRM → VERIFYING →
 * VERIFIED / BLOCKED_VERIFY_FAILED；⑥ 认领子态：WAIT_APPROVE → CLAIMED / CLAIM_EXCEPTION；
 * 终态：FAILED / TERMINATED。</p>
 *
 * <p><b>{@link #COMMIT_UNCONFIRMED} 不在任何一条主链上，也不在「成功」一侧。</b>
 * 它表达的是「提交那次 HTTP 发出去了，但我们没拿到确认」——这不代表失败，也不代表成功。
 * 把它归进成功态会让页面显示「已推送」而代码可能根本没进仓；归进失败态会诱导用户重试，
 * 而重试会造出第二个 commit。所以它单独落在「需人工核对」一侧，任何
 * {@code isSuccess}/{@code isTerminal} 类判定都不应把它算进去。用户点『核对提交』之后，
 * 平台按分支上的文件内容哈希去认领那次提交，认得出来才推进到 PUSHED。</p>
 */
public enum CodeGenStatus {
    PENDING("待启动"),
    MODE_SELECTED("模式已选择"),
    GENERATING("生成中"),
    GENERATED("已生成"),
    PUSHED("已推送分支"),
    MR_CREATED("已建 MR"),
    REVIEWING("代码评审中"),
    BLOCKED("模式B 阻断"),
    WAIT_REGISTER("待登记分支"),
    WAIT_MANUAL_CONFIRM("待手动确认"),
    VERIFYING("回查中"),
    VERIFIED("回查通过"),
    BLOCKED_VERIFY_FAILED("回查失败阻断"),
    WAIT_APPROVE("待 approve 认领"),
    CLAIMED("已认领"),
    CLAIM_EXCEPTION("认领异常"),
    /** 提交结果未知：代码可能已进仓，也可能没有。需按内容哈希核对认领，不可直接重试。 */
    COMMIT_UNCONFIRMED("提交待核对"),
    FAILED("失败"),
    TERMINATED("已终止");

    private final String label;

    CodeGenStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
