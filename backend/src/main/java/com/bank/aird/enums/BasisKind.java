package com.bank.aird.enums;

/**
 * 验收依据的类型（三种，PRD §4.2 / §5.2）。
 *
 * <p><b>两类必填字段互斥</b>（设计 §2.1 第三段）：</p>
 * <ul>
 *   <li>{@link #REPORT_INGEST} / {@link #COMMIT_VERIFY}：系统可核验 —— {@code factId} 与
 *       {@code factVerdictJson} 必填，{@code statement} 必须为 null；</li>
 *   <li>{@link #MANUAL}：人工声明 —— {@code statement} 必填，{@code factId} /
 *       {@code factVerdictJson} 必须为 null。</li>
 * </ul>
 *
 * <p><b>本类型不表达"依据是否为真"</b>：它只表达"这条依据指向哪种记录"。
 * 平台能核验的只有"该记录存在且属于本需求"，无法核验"这份记录能否证明这条验收条件"（设计 §8.1）。</p>
 *
 * <p><b>术语禁令</b>（lead 裁决 A / 设计 §7.4）：新代码禁止出现任何 {@code evidence}
 * 开头的标识符。本包内一律用 {@code basis}。</p>
 */
public enum BasisKind {

    /** 测试报告接收记录（{@code test_report_ingest}）。 */
    REPORT_INGEST("测试报告接收记录", true),

    /** 代码提交校验记录（{@code code_gen_verify_record}）。 */
    COMMIT_VERIFY("代码提交校验记录", true),

    /** 人工声明：平台未核实，只有人写的一段正文。 */
    MANUAL("人工声明", false);

    private final String label;

    /** true = 指向一条平台可核验的事实记录（必须有 factId + 快照）。 */
    private final boolean factual;

    BasisKind(String label, boolean factual) {
        this.label = label;
        this.factual = factual;
    }

    public String getLabel() {
        return label;
    }

    /** 是否需要（且允许）挂 {@code factId} + {@code factVerdictJson}。 */
    public boolean isFactual() {
        return factual;
    }

    /**
     * 按名称严格解析（大小写不敏感）。
     *
     * <p>非法值<b>不回落</b>到默认类型：把 {@code "FOO"} 当成 {@link #MANUAL} 会让一条
     * 打错的请求变成一条"人为声明"，静默改变事实性质。</p>
     *
     * @param raw 请求里的 kind 原文
     * @return 匹配的枚举；未匹配返回 {@code null}（由调用方抛 400）
     */
    public static BasisKind parse(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(java.util.Locale.ROOT);
        for (BasisKind value : values()) {
            if (value.name().equals(normalized)) {
                return value;
            }
        }
        return null;
    }
}
