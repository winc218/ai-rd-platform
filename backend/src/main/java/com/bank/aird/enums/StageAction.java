package com.bank.aird.enums;

/**
 * 阶段审批动作（StageApproval 留痕）。
 */
public enum StageAction {
    APPROVE,
    REJECT,
    SUBMIT,
    /** ④ 特性故事版本回滚（目标版本 active=true，其余 active=false，不删除任何数据）。 */
    ROLLBACK
}
