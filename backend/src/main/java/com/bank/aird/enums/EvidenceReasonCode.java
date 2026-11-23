package com.bank.aird.enums;

/**
 * 证据判定的<b>理由码与全部成句文案的唯一真值</b>（26 号文 §4 / §4.2 / §3.3）。
 *
 * <p><b>为什么文案必须集中在这一个文件里</b>：同一句话如果前端写一份、导出件写一份、后端再写一份，
 * 三处迟早分叉；而这里的每一句都是对客口径（「平台能说」/「界面必须写」），分叉一次就是一次
 * 虚假陈述。契约测试 {@code EvidenceVocabularyContractTest} 会扫描整个 {@code src/main}，
 * 除本文件外出现这些成句文案即判失败。</p>
 *
 * <p><b>两类码别混用</b>：</p>
 * <ul>
 *   <li>{@link EvidenceReasonCode}：解释「现在为什么是这一档」（可多条，按「离结论最近」排序）；</li>
 *   <li>{@link EvidenceReasonCode.Blocker}：解释「为什么不是上一档」（每次判定只给一条，名字带档位前缀）。</li>
 * </ul>
 */
public enum EvidenceReasonCode {

    /** 该阶段四张表全无行 → E0。 */
    NO_RECORD("该阶段无任何可回查记录"),

    /** 有产物但无任何可校验锚点 → E1 成立，且不可上行。 */
    TEXT_ONLY("该结论来自人工/模型自述，平台未核实"),

    /** 仓库里查无此提交 → 停在 E1。 */
    COMMIT_NOT_FOUND("仓库中查无此提交"),

    /** 历史行：没有整数列，且 {@code passed != true} → 停在 E1。 */
    CHANGED_COUNT_UNKNOWN("历史回查记录只有「回查未通过」，无法区分「读不出来」与「确实无变更」，不据此判 E2"),

    /** 变更文件数为 0 → 停在 E1。 */
    NO_CHANGED_FILES("该提交相对基线没有文件变更"),

    /** 该阶段没有接收过报告 → 停在 E2。 */
    REPORT_ABSENT("未收到可绑定的测试报告，测试是否执行未知"),

    /** 报告声明的提交与被验提交不一致 → 停在 E2。 */
    REPORT_OWNERSHIP_MISMATCH("报告声明的提交与被验提交不一致"),

    /** 平台无提交记录，报告只能自证 → 停在 E2。 */
    REPORT_OWNERSHIP_UNVERIFIABLE("平台无该需求的提交记录，报告只能自证"),

    /** 上传通道：有 VERIFIED 报告但没做过代码树对账 → 停在 E2。 */
    REPORT_UPLOAD_ONLY("报告由上传通道送入，平台未能在代码树中定位同名文件，无法断言该报告属于该提交的代码树"),

    /** 树取到了但没有报告文件 → 停在 E2。 */
    REPORT_TREE_NOT_FOUND("该提交的代码树中不存在报告文件"),

    /**
     * 仓库里有同名文件，但不在约定路径下 → 停在 E2。
     *
     * <p><b>为什么不复用 {@link #REPORT_TREE_NOT_FOUND}</b>：说吧「树里没有」会让客户以为平台翻遍了
     * 整个仓库没找到，而事实是平台<b>只看了约定目录</b>。两句话对应的下一步动作也不同：
     * 前者去查流水线有没有产出，后者去改 CI 的输出目录。</p>
     */
    REPORT_PATH_NOT_CONVENTIONAL("报告未提交到约定路径（%s），平台不按文件名猜归属"),

    /** 有同名文件但字节不一致 → 停在 E2。 */
    REPORT_TREE_MISMATCH("该提交的代码树中的报告文件与收到的文件内容不一致"),

    /** 取树/读文件调用失败 → 停在 E2（<b>未取得</b>，不是不存在）。 */
    REPORT_TREE_READ_FAILED("未能读取该提交的代码树（原因：%s），这是未取得，不是不存在"),

    /**
     * 上传方**声明了**报告所在提交，但那个提交读不到 → 停在 E2。
     *
     * <p><b>为什么不回落到「按代码提交取树」</b>：回落会把「我编了一个提交号」洗成正常路径——
     * 声明本身没被验证，却又不留任何痕迹。声明与验证是一对，声明失败就得如实说失败。</p>
     */
    DECLARED_REPORT_COMMIT_UNREADABLE("声明的报告所在提交（%s）不可读取或不存在"),

    /** 树对上了，但树里的 build-info 指向的不是本次被验的代码提交 → 停在 E2。 */
    REPORT_BUILD_INFO_POINTS_ELSEWHERE("报告所在提交的 build-info 指向了别的提交（%s），不是本次被验的代码提交（%s）"),

    /** 树校验通过，但树里 build-info 的自述 commit 不等于被验 commit → 停在 E2。 */
    REPORT_BUILD_INFO_COMMIT_MISMATCH("报告所在提交的 build-info 声明的 commit 与被验提交不一致"),

    /** 报告与代码在同一提交 → 停在 E3。 */
    SAME_COMMIT_NO_ORDERING("报告与代码在同一提交中，无法证明报告产生于代码提交之后"),

    /** GitLab 本期无祖先关系能力 → 停在 E3。 */
    ANCESTRY_UNSUPPORTED_PLATFORM("该托管平台未提供提交祖先关系查询，平台无法证明报告产生于代码提交之后"),

    /**
     * 祖先查询失败 → 停在 E3（<b>不知道方向就只说不知道</b>）。
     *
     * <p>这条文案里刻意不出现「在先 / 在后」：写成「不是『报告在先』」虽然本意是否定，
     * 但界面上那一行读起来仍像是在讨论方向，而平台此刻对方向一无所知。</p>
     */
    ANCESTRY_UNKNOWN("未能判定提交先后关系（原因：%s），方向未知"),

    /** 明确查到不是后代 → 停在 E3。 */
    ANCESTRY_NOT_DESCENDANT("报告所在提交不是被验提交的后代"),

    /**
     * E4 成立时补的一句话（两个占位符：报告提交短 sha、代码提交短 sha）。
     *
     * <p><b>为什么要把两个 sha 写出来</b>：「报告产生于代码提交之后」是一句结论；
     * 审计的人需要能自己去看是哪两个提交。只说结论不给锚点，等于要求对方无条件相信平台。</p>
     */
    REPORT_DESCENDANT_OF_CODE("报告所在提交 %s 是代码提交 %s 的后代"),

    /** E5 检查项：平台不执行测试。 */
    PLATFORM_EXECUTED_NONE("平台不执行测试，本档本期不实现"),

    // ---------- 身份锚侧 ----------

    /** 牵头人未解析 / 无 git 邮箱 → A0。 */
    LEADER_UNRESOLVED("无法完成作者一致性校验：%s"),

    /** 回查未通过 → 平台根本没做作者校验 → A0（<b>不是</b>作者不一致）。 */
    VERIFY_NOT_PASSED("回查未通过，平台未做作者一致性校验（不是作者不一致）"),

    /** 自述不一致 → A0（红，这是真问题）。 */
    AUTHOR_EMAIL_MISMATCH("提交作者自述不一致：%s"),

    /** 自述一致 → A1。 */
    AUTHOR_EMAIL_MATCHED("提交人自述为 %s，平台未验证身份"),

    /** 结构性保留：本期不做身份验证。 */
    A2_NOT_IMPLEMENTED("平台本期不做身份验证（无 GPG 验签、无平台签发凭据）");

    private final String template;

    EvidenceReasonCode(String template) {
        this.template = template;
    }

    /**
     * 中文文案（可能含一个 {@code %s} 占位符）。
     *
     * @return 永不为空的中文模板
     */
    public String template() {
        return template;
    }

    /**
     * 填参后的成品文案。
     *
     * @param args 占位符实参（0 或 1 个）
     * @return 成品文案
     */
    public String message(Object... args) {
        return args == null || args.length == 0 ? template : String.format(template, args);
    }

    /**
     * 证据等级对应的「平台能说」原句（26 号文 §4）。
     *
     * <p>放在本文件是因为这里是文案唯一真值；{@link EvidenceLevel} 只留短档位名。</p>
     *
     * @param level      等级
     * @param changedCount E2 用的变更文件数（其它档忽略，可传 null）
     * @return 成品文案
     */
    public static String levelStatement(EvidenceLevel level, Integer changedCount) {
        if (level == null) {
            return "未判定";
        }
        return switch (level) {
            case E0 -> "未取得任何证据";
            case E1 -> "该结论来自人工/模型自述，平台未核实";
            // 数未知（IMPLIED_BY_PASSED）时不许编一个数字出来：宁可说清楚"未单独记录"
            case E2 -> changedCount == null
                    ? "commit 真实存在（变更文件数未单独记录，由「回查通过」推导）"
                    : "commit 真实存在，变更 " + changedCount + " 个文件";
            case E3 -> "该报告属于该 commit";
            case E4 -> "报告产生于代码提交之后";
            case E5 -> "平台执行并产出";
        };
    }

    /**
     * 身份锚对应的「界面必须写」原句（26 号文 §4.2）。
     *
     * @param anchor  锚
     * @param subject A1 用的提交人自述（如 {@code 张三 / a@b.com}），可空
     * @return 成品文案
     */
    public static String anchorStatement(IdentityAnchor anchor, String subject) {
        if (anchor == null) {
            return "提交人未知";
        }
        return switch (anchor) {
            case A0 -> "提交人未知";
            case A1 -> AUTHOR_EMAIL_MATCHED.message(subject == null || subject.isBlank() ? "（未记录）" : subject);
            case A2 -> "提交身份已由平台验证";
        };
    }

    /**
     * 「为什么不是上一档」的码。名字带目标档位前缀（{@code E2_}…{@code E5_}），与 reason code 区分开，
     * 避免有人把 blocker 塞进 {@code reasonCodes}。
     */
    public enum Blocker {

        /** 已在本平台可达上限，不存在"上一档"。 */
        NONE("不适用（已是本平台可达上限）"),

        /** 目标档 E5：本期不实现。 */
        E5_PLATFORM_DOES_NOT_EXECUTE("不适用（本期不实现）：平台不执行测试，本档无法成立"),

        /** 目标档 E4：报告与代码同提交。 */
        E4_SAME_COMMIT("报告与代码在同一提交中，无法证明先后"),

        /** 目标档 E4：该平台没有祖先关系能力。 */
        E4_ANCESTRY_UNSUPPORTED_PLATFORM("该托管平台未提供提交祖先关系查询"),

        /** 目标档 E4：祖先查询失败。 */
        E4_ANCESTRY_UNKNOWN("未能判定提交先后关系（原因：%s）"),

        /** 目标档 E4：明确不是后代。 */
        E4_ANCESTRY_NOT_DESCENDANT("报告所在提交不是被验提交的后代"),

        /** 目标档 E3：没有报告。 */
        E3_REPORT_ABSENT("未收到可绑定的测试报告"),

        /** 目标档 E3：上传通道，未做树对账。 */
        E3_REPORT_UPLOAD_ONLY("报告由上传通道送入，未做代码树对账"),

        /** 目标档 E3：树里没有报告文件。 */
        E3_TREE_NOT_FOUND("该提交的代码树中不存在报告文件"),

        /** 目标档 E3：仓库里有同名文件，但不在约定路径下（平台不猜归属）。 */
        E3_REPORT_PATH_NOT_CONVENTIONAL("报告未提交到约定路径（.aird/reports/<stage>/），平台不按文件名猜归属"),

        /** 目标档 E3：树里有同名文件但内容不一致。 */
        E3_TREE_MISMATCH("代码树中的报告文件与收到的文件内容不一致"),

        /** 目标档 E3：取树失败（未取得，不是不存在）。 */
        E3_TREE_READ_FAILED("未能读取代码树（原因：%s），这是未取得，不是不存在"),

        /** 目标档 E3：声明了报告所在提交，但读不到（不回落成按代码提交取树）。 */
        E3_DECLARED_REPORT_COMMIT_UNREADABLE("声明的报告提交不可读取或不存在"),

        /** 目标档 E3：树里的 build-info 指向了别的提交。 */
        E3_BUILD_INFO_COMMIT_MISMATCH("报告所在提交的 build-info 指向了别的提交，不是本次被验的代码提交"),

        /** 目标档 E3：报告归属不可信。 */
        E3_REPORT_OWNERSHIP_UNTRUSTED("报告归属不是 VERIFIED（自证或声明不一致）"),

        /** 目标档 E2：仓库里查无此提交。 */
        E2_COMMIT_NOT_FOUND("仓库中查无此提交"),

        /** 目标档 E2：历史行没有变更文件数。 */
        E2_UNKNOWN_CHANGED_COUNT("历史回查记录没有变更文件数，且无法由「回查通过」推导"),

        /** 目标档 E2：确实没有文件变更。 */
        E2_NO_CHANGED_FILES("该提交相对基线没有文件变更"),

        /** 目标档 E2：没有回查记录。 */
        E2_NO_VERIFY_RECORD("没有回查记录"),

        /** 目标档 E1：该阶段没有产物。 */
        E1_NO_PRODUCT("该阶段没有任何可回查产物");

        private final String text;

        Blocker(String text) {
            this.text = text;
        }

        /**
         * 中文说明（可能含一个 {@code %s}）。
         *
         * @return 永不为空
         */
        public String text() {
            return text;
        }

        /**
         * 填参后的成品文案。
         *
         * @param args 占位符实参
         * @return 成品文案
         */
        public String message(Object... args) {
            return args == null || args.length == 0 ? text : String.format(text, args);
        }
    }
}
