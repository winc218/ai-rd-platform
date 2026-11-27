package com.bank.aird.enums;

/**
 * 依据行四态（设计 §3.2），与 AC 六态<b>正交</b>：
 * 依据失效 ≠ 验收失效（一条依据的记录查不到了，那条 AC 仍然是「已验收、有依据」）。
 *
 * <p><b>{@link #FACT_CHANGED} 现实中不可达</b>：两类事实表都是只追加不可改
 * （{@code test_report_ingest} / {@code code_gen_verify_record}），所以"挂载后结论变了"
 * 在当前事实源上不可能发生，现实里只会出现 {@link #FACT_VANISHED}。仍实现该档是为防将来
 * 某张事实表变成可变表；<b>不得</b>把它当能力写在界面说明里（设计 §3.2 末段）。</p>
 *
 * <p><b>文案纪律</b>：{@link #getStatement()} 是<b>唯一真值</b>，前端零字面量。
 * 四句一律不含「通过」「达标」「已验证」「已核验」——本平台不判断依据是否为真
 * （{@link #FACT_MATCHED} 里的"平台可回查"说的是"记录当时存在且属于本需求"，不是"结论达标"）。</p>
 *
 * <p><b>label 与 statement 必须用同一套动词</b>：label 是列表里的短标签、statement 是展开时的长句，
 * 同一个界面上两块内容。改一处不改另一处，就会出现"列表说可回查、点开说已核实"——
 * 用户会以为点开之后平台额外做了什么。这条在本版定稿过程中真实发生过两次
 * （{@code FACT_MATCHED} 的 label 与 statement、以及六态标签），所以
 * {@code AcceptanceBasisStatesTest} 里有一条闸门直接禁掉「已核实」这个词。</p>
 *
 * <p><b>标签用顿号而不是中点</b>：原设计（设计 §3.2）是「平台已核实·结论未变」的 U+00B7 中点，
 * 而 {@code TextInvariants.assertReadable} 的允许区块里没有 U+00B7，照抄会让文案断言必然红。
 * 为 6 个标签放宽全仓闸门不划算，统一改顿号「、」，语义零变化。</p>
 */
public enum BasisState {

    /** 人工声明：平台未核实其内容。 */
    MANUAL_STATEMENT("人工声明", "平台未核实：以下为人工声明"),

    /**
     * 平台能回查到这条记录，且结论与挂载时一致。
     *
     * <p><b>标签是「平台可回查」而不是「平台已核实」</b>（lead 裁决）：人工声明那侧的整句是
     * 「平台未核实：以下为人工声明」，两者会在<b>同一屏</b>并排出现——一句说"核实了"、
     * 一句说"没核实"，用户只能问到底哪个。平台真正能做的只有"这条记录还在、内容与当时一致"，
     * 做不到"核实结论对不对"，所以「可回查」才是准确的措辞。</p>
     */
    FACT_MATCHED("平台可回查、结论未变", "平台可回查该记录当时存在且属于本需求；结论与挂载时一致"),

    /** 记录仍在，但结论与挂载时不同（当前事实源下不可达，见类注释）。 */
    FACT_CHANGED("挂载后结论已变化", "该事实记录仍在，但结论与挂载时不同；平台已如实并置两者"),

    /** 记录已不存在（被数据清除等）。不阻断、不报错，只呈现。 */
    FACT_VANISHED("依据记录已不存在", "挂载时这条记录存在，现在查不到了（可能被数据清除）");

    private final String label;
    private final String statement;

    BasisState(String label, String statement) {
        this.label = label;
        this.statement = statement;
    }

    public String getLabel() {
        return label;
    }

    /** 给人看的整句说明（前端直接渲染，不得在 .tsx 里重写）。 */
    public String getStatement() {
        return statement;
    }
}
