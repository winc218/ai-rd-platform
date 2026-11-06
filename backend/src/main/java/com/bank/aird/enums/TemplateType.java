package com.bank.aird.enums;

/**
 * 模板类型：需求说明书模板 / 需求规格说明书模板（分页签管理）。
 */
public enum TemplateType {
    REQ_SPEC("需求说明书模板"),
    SRS("需求规格说明书模板");

    private final String label;

    TemplateType(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
