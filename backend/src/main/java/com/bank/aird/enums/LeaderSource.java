package com.bank.aird.enums;

/**
 * 牵头人取值来源（3 级，对齐 07 §15.3 / §16.1）。
 *
 * <p>取值优先级：STORY（故事级）&gt; REPO（仓库级，可人工指定）&gt; REQ（需求级）。</p>
 */
public enum LeaderSource {
    STORY("故事级"),
    REPO("仓库级"),
    REQ("需求级");

    private final String label;

    LeaderSource(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
