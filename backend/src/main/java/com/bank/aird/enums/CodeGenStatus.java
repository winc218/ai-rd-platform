package com.bank.aird.enums;

/**
 * 代码生成任务状态（对齐 07 §2.3 / §3 状态机）。
 *
 * <p>模式A：PENDING → MODE_SELECTED → GENERATING → GENERATED → PUSHED → MR_CREATED → REVIEWING；
 * 模式B：MODE_SELECTED → BLOCKED → WAIT_REGISTER → WAIT_MANUAL_CONFIRM → VERIFYING →
 * VERIFIED / BLOCKED_VERIFY_FAILED；⑥ 认领子态：WAIT_APPROVE → CLAIMED / CLAIM_EXCEPTION；
 * 终态：FAILED / TERMINATED。</p>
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
