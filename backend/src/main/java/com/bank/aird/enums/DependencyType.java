package com.bank.aird.enums;

/**
 * 跨仓库变更依赖类型（对齐 07 §2.2.6）。
 */
public enum DependencyType {
    API_CONTRACT("接口契约"),
    FIELD_SYNC("字段同步"),
    SCHEMA("数据库结构"),
    OTHER("其他");

    private final String label;

    DependencyType(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
