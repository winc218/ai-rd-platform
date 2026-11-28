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
    /**
     * 【P0-1】计划已产出，等人工确认。<b>此状态下产物为零</b>——一个文件都还没生成。
     *
     * <p>它落在 {@code MODE_SELECTED} 与 {@code GENERATING} 之间，表达"平台已经准备好，
     * 但人还没按下确认"。谁把它读成"生成中"都会说错话：页面上会显示"生成中"而实际零调用，
     * 用户会一直等一个不会来的结果。</p>
     *
     * <p><b>四处状态白名单的判定结论见设计 §6</b>：在途/可跨仓/可重做三处都<b>不该</b>包含它，
     * 只有 {@code FileLevelRetryService.PRE_GENERATION_STATUSES}（决定文案）需要。</p>
     */
    PLAN_PENDING("待确认改动计划"),
    /**
     * 【P0-1】人已确认，正在生成。一般是瞬时态，很快就转 {@code GENERATED}。
     *
     * <p>保留它而不是"确认后直接写 GENERATING"，是因为「人确认过」这件事要在库里可查：
     * 生成失败时任务会转 {@code FAILED}，而计划行上虽然有 {@code confirmed_by}，
     * 但那是另一张表——排查时人会先看任务行。两个状态各自说自己那一层的事实。</p>
     */
    PLAN_CONFIRMED("改动计划已确认"),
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
