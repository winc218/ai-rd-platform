package com.bank.aird.enums;

/**
 * 仓库状态（对齐 07 §2.2.1）。停用优先于删除（#48）。
 */
public enum RepoStatus {
    ACTIVE("启用"),
    DISABLED("停用"),
    INDEXING("索引中"),
    INDEX_FAILED("索引失败");

    private final String label;

    RepoStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
