package com.bank.aird.enums;

/**
 * 仓库记忆索引状态（对齐 07 §2.2.4）。
 */
public enum IndexStatus {
    NOT_INDEXED("未索引"),
    INDEXING("索引中"),
    INDEXED("已索引"),
    INCREMENTAL("增量更新"),
    FAILED("失败");

    private final String label;

    IndexStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
