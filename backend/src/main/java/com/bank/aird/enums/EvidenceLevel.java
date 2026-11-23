package com.bank.aird.enums;

/**
 * 证据等级（E0~E5）——26 号文 §3 的<b>描述</b>维度，与身份锚（{@link IdentityAnchor}）正交。
 *
 * <p><b>两条硬规矩，别在这里加"方便字段"：</b></p>
 * <ol>
 *   <li><b>不许带界面成句文案</b>。26 号文 §4 那几句「平台能说」只允许出现在
 *       {@link EvidenceReasonCode}（文案唯一真值），否则前后端/导出件会各拿一份、迟早分叉
 *       （本仓已经栽过一次：`IDENTITY_CHECK_LABEL` 那份并行真值）。</li>
 *   <li><b>不许有"达标/通过/可信"这类可被当门禁读的名字</b>。等级不参与放行（26 号文 §2.3 /
 *       设计 §1）：谁在这里加一个 {@code isPass()}，下一个人就会把它接进 {@code CoverageGate}。</li>
 * </ol>
 *
 * <p><b>声明顺序即阶梯顺序</b>（{@code values()[0] == E0}）：判定函数自上而下逐档试，
 * 枚举顺序被契约测试钉住，不许重排。</p>
 */
public enum EvidenceLevel {

    /** 无证据：该阶段无任何可回查记录。 */
    E0("无证据"),

    /** 自述：有人写的或模型生成的产物，但没有任何可校验锚点。 */
    E1("自述"),

    /** 锚定：commit 真实存在且相对基线有变更（来源必须是整数列，不许解析中文句子）。 */
    E2("锚定"),

    /** 绑定：报告与某个提交的代码树做过字节级对账。 */
    E3("绑定"),

    /** 时序：额外证明了报告所在提交是被验提交的严格后代。 */
    E4("时序"),

    /** 执行：平台自身在受控环境执行并产出报告。<b>本期恒不可达</b>，见 {@link #E5} 注释。 */
    E5("执行");

    private final String label;

    EvidenceLevel(String label) {
        this.label = label;
    }

    /** 简短档位名（用于下拉/紧凑展示）。<b>不是</b>「平台能说」那句话，那句话在 {@link EvidenceReasonCode}。 */
    public String getLabel() {
        return label;
    }

    /**
     * 本期是否可能被判定出来。
     *
     * <p><b>E5 恒为 false</b>：平台不执行任何命令、也不产出报告（26 号文 §2.3）。判定器对 E5 的检查
     * 恒不成立，且契约测试断言解析结果永不等于 E5——不留"以后好扩展"的口子，那种口子最后会变成
     * 界面上的一个绿色标签。</p>
     *
     * @return true = 本期可达
     */
    public boolean reachableInThisRelease() {
        return this != E5;
    }
}
