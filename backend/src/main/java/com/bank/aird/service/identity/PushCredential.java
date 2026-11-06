package com.bank.aird.service.identity;

import java.util.Arrays;

/**
 * push 凭据（内存态，对齐 07 §16.3.3 / §16.3.6）。
 *
 * <p>路径A 下即牵头人本人 PAT/OAuth token；<b>仅在提交瞬间于内存解密使用，用后立即清零</b>
 * （{@link #clearSecret()}）。<b>不得</b>经任何接口/日志回显明文。</p>
 *
 * <p>GitLab REST 鉴权：以 {@code PRIVATE-TOKEN} 头承载 {@link #secret()}，故 {@code username} 通常不参与
 * 鉴权（保留以兼容用户名/密码型凭据）。</p>
 */
public final class PushCredential {

    private final String username;
    private char[] secret;

    public PushCredential(String username, String secret) {
        this.username = username;
        this.secret = secret == null ? new char[0] : secret.toCharArray();
    }

    public String username() {
        return username;
    }

    /** 明文密钥（使用方须在 finally 中调用 {@link #clearSecret()}）。 */
    public String secret() {
        return secret == null ? null : new String(secret);
    }

    public boolean hasSecret() {
        return secret != null && secret.length > 0;
    }

    /** 用后即清（内存清零）。 */
    public void clearSecret() {
        if (secret != null) {
            Arrays.fill(secret, '\0');
            secret = new char[0];
        }
    }

    @Override
    public String toString() {
        // 防日志泄露：绝不打印明文
        return "PushCredential{username=" + username + ", secret=****}";
    }
}
