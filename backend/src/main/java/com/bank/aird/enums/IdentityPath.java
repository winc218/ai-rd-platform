package com.bank.aird.enums;

/**
 * 提交身份路径选择（对齐 07 §16.3.2）。默认 {@code AUTO_PATH_A}。
 *
 * <p>路径A：牵头人本人凭据 push（主推）；路径B：服务账号 push + 注入（特例开启）；
 * 路径C：牵头人本机半自动（兜底）。</p>
 */
public enum IdentityPath {
    AUTO_PATH_A("路径A 牵头人本人凭据"),
    FORCE_B("路径B 服务账号代提交"),
    FORCE_C("路径C 半自动");

    private final String label;

    IdentityPath(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
