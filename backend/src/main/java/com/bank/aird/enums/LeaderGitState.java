package com.bank.aird.enums;

/**
 * 牵头人 Git 身份「能否用于代码生成」的判定状态（对齐 07 §16.2 / §16.7.3 / PRD §4L.3）。
 *
 * <p><b>为什么要有这个枚举</b>：界面要显示「牵头人的 Git 身份能不能用」，就必须先有结论。
 * 曾经前端拿「这一行有 leaderId」推出了一个绿色 ✓「Git 身份已维护」——
 * 那是凭空结论（{@code RepoLeaderVO} 当时连 gitName/gitEmail 都没有返回）。
 * 结论只能来自后端：判定顺序抄 {@link com.bank.aird.service.identity.GitIdentityValidator}
 * 那一份（缺字段 → 黑名单域 → 不在白名单 → 邮箱未验证 → OK），<b>不在此另立白名单/黑名单</b>。</p>
 *
 * <p><b>黑名单与白名单都是 {@link #DOMAIN_NOT_ALLOWED}</b>：对用户的可操作下一步相同
 * （改成行内邮箱），但 {@link #hint(String, boolean)} 会区分两种情况——黑名单命中更像
 * 「白名单被误配」，不在白名单更像「用户填错邮箱」，排查方向不同。</p>
 *
 * <p><b>hint 是给 Tooltip 用的「下一步该做什么」</b>，不是给人猜的。文案放在后端而不是前端，
 * 是因为本仓已经因为「同一件事两份文案」被修过多次：{@code stateLabel}/{@code hint}
 * 随 VO 一起返回，前端只管配色，不再各自抄一套措辞。</p>
 *
 * <p><b>{@link #OK} 不等于「身份已验证」</b>：它只表示「邮箱域在白名单内且被标记为已验证」，
 * 平台核对的是<b>配置</b>，不是提交人。所以 {@link #getHint} 末尾那句
 * 「平台只校验配置，不验证提交人身份」必须保留——否则读者会把「已配置」读成「身份已验证」。</p>
 */
public enum LeaderGitState {

    /** 未填 Git 姓名/邮箱（或牵头人不存在）：代码生成被阻断。 */
    NOT_MAINTAINED("未维护 Git 身份",
            "未填 Git 姓名/邮箱，代码生成会被阻断。请到「用户管理」补 Git 身份（gitName/gitEmail）。",
            null),

    /** 邮箱域不在行内企业域白名单（含个人邮箱域）：代码生成被阻断。 */
    DOMAIN_NOT_ALLOWED("邮箱域不在白名单",
            "邮箱域不在行内白名单（当前白名单：{domains}），代码生成会被阻断。"
                    + "个人邮箱域（gmail/qq/163 等）一律拒绝，请到「用户管理」改为行内企业邮箱。",
            // 黑名单命中单独一套文案：和「不在白名单」的排查方向不同——
            // 前者可能是运维把个人邮箱域误加进了白名单，后者是用户自己填错了邮箱。
            "该邮箱域被明确禁止（个人邮箱域黑名单），不是「恰好没在白名单里」，代码生成会被阻断。"
                    + "请到「用户管理」改为行内企业邮箱（当前白名单：{domains}）；"
                    + "若确认该域本应允许，请运维纠正 app.git-identity.allowed-domains 的误配。"),

    /** 邮箱域合法但未被标记为已校验：代码生成被阻断。 */
    EMAIL_UNVERIFIED("邮箱未标记为已验证",
            "Git 邮箱未标记为已验证，代码生成会被阻断。请到「用户管理」完成邮箱校验并标记「已验证」。",
            null),

    /** 配置齐备且通过校验：可参与代码生成（注意：平台只校验配置，不验证提交人身份）。 */
    OK("Git 身份已配置",
            "邮箱域在白名单内且已验证，可参与代码生成。平台只校验配置，不验证提交人身份。",
            null);

    /** 白名单占位符（由 {@link #hint(String)} 填充，避免 hint 里硬编码某个项目的域）。 */
    private static final String DOMAINS_PLACEHOLDER = "{domains}";

    private final String label;
    private final String hintTemplate;
    /** 黑名单命中时的专用 hint 模板（仅 {@link #DOMAIN_NOT_ALLOWED} 有，其余为 null）。 */
    private final String blockedHintTemplate;

    LeaderGitState(String label, String hintTemplate, String blockedHintTemplate) {
        this.label = label;
        this.hintTemplate = hintTemplate;
        this.blockedHintTemplate = blockedHintTemplate;
    }

    /** 中文标签（前端直接展示，不再自建映射）。 */
    public String getLabel() {
        return label;
    }

    /** 原始 hint 模板（含 {@code {domains}} 占位符；一般用 {@link #hint(String, boolean)}）。 */
    public String getHintTemplate() {
        return hintTemplate;
    }

    /**
     * 渲染 hint（给 Tooltip 用，写清「下一步该做什么」）。
     *
     * @param allowedDomains 当前白名单域（逗号分隔；可空，空时显示「未配置」）
     * @return 可直接展示的中文提示，非空
     */
    public String hint(String allowedDomains) {
        return hint(allowedDomains, false);
    }

    /**
     * 渲染 hint（区分「黑名单命中」与「不在白名单」两种不合法域）。
     *
     * <p>两者都是 {@link #DOMAIN_NOT_ALLOWED}（对用户的可操作下一步相同：改成行内邮箱），
     * 但排查方向不同：黑名单命中往往是<b>配置被误改</b>（个人邮箱域被加进了白名单），
     * 不在白名单则通常是<b>用户填错邮箱</b>。hint 必须把这个差别说出来，
     * 否则运维会照着「请用户改邮箱」查一圈，而问题其实在配置里。</p>
     *
     * @param allowedDomains 当前白名单域（逗号分隔；可空）
     * @param blockedDomain  是否命中了个人邮箱黑名单
     * @return 可直接展示的中文提示，非空
     */
    public String hint(String allowedDomains, boolean blockedDomain) {
        String template = blockedDomain && blockedHintTemplate != null ? blockedHintTemplate : hintTemplate;
        return applyDomains(template, allowedDomains);
    }

    /** 该状态是否允许参与代码生成（只有 {@link #OK} 为 true）。 */
    public boolean isUsable() {
        return this == OK;
    }

    private static String applyDomains(String template, String allowedDomains) {
        if (!template.contains(DOMAINS_PLACEHOLDER)) {
            return template;
        }
        String domains = allowedDomains == null || allowedDomains.isBlank() ? "未配置" : allowedDomains;
        return template.replace(DOMAINS_PLACEHOLDER, domains);
    }
}
