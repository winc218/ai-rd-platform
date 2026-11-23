package com.bank.aird.enums;

/**
 * 身份锚（A0~A2）——26 号文 §4.2 的<b>身份</b>维度，与证据等级（{@link EvidenceLevel}）正交。
 *
 * <p><b>A1 = {@code identity_matched == TRUE}，仅此一条。</b>它比的是 commit 的
 * {@code author_email}（git 本地随手可改的自述字段）与 `users.git_email`（平台里一行配置）——
 * 两边都是填进去的值，一致只证明"两处填的一样"。</p>
 *
 * <p><b>{@code git_email_verified} 不参与本判定，不得据此升 A2。</b>它由「用户自己填的邮箱域命中白名单」
 * 置真，验证的是"域名是不是我们公司的"，不是"这个邮箱是不是你的"；域校验开关自 2026-11-23 起默认关闭后
 * 连域都不查。把配置校验当身份验证，正是本仓反复出现的误读。</p>
 *
 * <p><b>A2 本期恒不可达</b>：平台既没有解析 GPG 验签（{@code verification}/{@code signature}），
 * 也没有签发用于推送的凭据（模式B 用的是牵头人本人的 token，平台没有签发它）。</p>
 */
public enum IdentityAnchor {

    /** 无：未做校验、无法校验，或自述不一致（后者是**真问题**，界面必须红）。 */
    A0("无"),

    /** 自述：作者邮箱与登记牵头人一致。界面文案必须带「自述」二字。 */
    A1("自述"),

    /** 受控：GPG 验签通过或平台签发凭据。<b>本期恒不可达</b>。 */
    A2("受控");

    private final String label;

    IdentityAnchor(String label) {
        this.label = label;
    }

    /** 简短档位名。<b>不是</b>「界面必须写」那句话，那句话在 {@link EvidenceReasonCode}。 */
    public String getLabel() {
        return label;
    }

    /**
     * 本期是否可能被判定出来。
     *
     * @return true = 本期可达；A2 恒为 false
     */
    public boolean reachableInThisRelease() {
        return this != A2;
    }
}
