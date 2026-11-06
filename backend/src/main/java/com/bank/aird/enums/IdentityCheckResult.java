package com.bank.aird.enums;

/**
 * 提交身份校验结果（模式B 回查，对齐 07 §15.3）。
 *
 * <p>v10.0 追加 CREDENTIAL_MISSING / CREDENTIAL_INVALID（个人凭据缺失/失效）。</p>
 */
public enum IdentityCheckResult {
    OK("一致"),
    MISMATCH("不一致"),
    NOT_MAINTAINED("未维护身份"),
    CREDENTIAL_MISSING("凭据缺失"),
    CREDENTIAL_INVALID("凭据失效");

    private final String label;

    IdentityCheckResult(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
