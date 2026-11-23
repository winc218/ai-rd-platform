package com.bank.aird.enums;

/**
 * 「变更文件数」这个事实的<b>来源</b>。导出件与界面必须显示它。
 *
 * <p><b>为什么来源也要当成一等事实</b>：光写「变更 6 个文件」，分不清是**查出来的**（`COLUMN`）
 * 还是从 `passed=true` **推出来的**（`IMPLIED_BY_PASSED`）。后者只在历史行上成立：
 * `code_gen_verify_record.passed` 的实际值是 {@code E2 ∧ A1}（回查里是
 * {@code finalPassed = result.passed() && identityOk}），所以
 * 「passed=true ⟹ changedCount>0」这个蕴含成立、可以单向借用；反过来
 * 「passed=false」推不出任何东西（可能是读不出来，也可能确实没变更）。</p>
 */
public enum ChangedCountSource {

    /** 来自整数列 {@code code_gen_verify_record.changed_file_count}（V39 起写入）。 */
    COLUMN("查自回查记录"),

    /**
     * 历史行：整数列为 null，但 {@code passed=true}。
     *
     * <p>逻辑蕴含（E2 ∧ A1 ⟹ E2）成立，所以这个推导是可靠的，但**必须标注**——
     * 否则谁也看不出这句"变更 N 个文件"其实没有数。</p>
     */
    IMPLIED_BY_PASSED("历史回查记录，由「回查通过」推导"),

    /** 没有数、也推不出来（历史行的 `passed=false`，或根本没回查过）。 */
    MISSING("无变更文件数");

    private final String label;

    ChangedCountSource(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
