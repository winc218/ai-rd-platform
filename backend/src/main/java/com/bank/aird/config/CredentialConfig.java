package com.bank.aird.config;

import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * 个人 Git 凭据加密 / 代提交配置（对齐 07 §16.3.6 / §21.6 接口 69）。
 *
 * <p><b>加密</b>：AES-256-GCM（JDK 内置 JCE，无新增依赖）。密钥只有一个来源：
 * {@code aes-key-ref}（环境变量名）指向的环境变量；{@code default-aes-key} 是仅供 dev/test 的
 * 配置内密钥。<b>代码里没有任何内置密钥</b>——没有配置就拒绝加解密（fail-closed，见
 * {@link com.bank.aird.service.identity.LocalAesKeyProvider}）。</p>
 *
 * <p><b>代提交开关</b>（对齐 60-3）：{@code allow-service-account-impersonation} 默认 {@code false}
 * （默认不允许服务账号 push「author 非本人」）；其唯一权威存放点为
 * {@link CodeGenConcurrencyConfig#isAllowServiceAccountImpersonation()}（T01 已落地，避免双源），
 * 凭据配置接口（接口 69）读写亦指向该处。</p>
 */
@Configuration
@Data
public class CredentialConfig {

    /** 密钥来源引用（环境变量名）；优先于 {@code default-aes-key}。示例：{@code AES_KEY_REF}。 */
    @Value("${app.credential.aes-key-ref:}")
    private String aesKeyRef = "";

    /**
     * 配置内的开发密钥（Base64/明文，须 16/24/32 字节）。
     *
     * <p><b>仅 dev/test 生效</b>：生产环境用它会被直接拒绝，必须改走 {@code aes-key-ref}
     * 指向的环境变量。长度不足（非 16/24/32 字节）同样直接拒绝，不静默补零。</p>
     */
    @Value("${app.credential.default-aes-key:}")
    private String defaultAesKey = "";

    /** 凭据到期预警阈值（天，PRD §4L.5 C4；默认 7）。 */
    @Value("${app.credential.expiry-warn-days:7}")
    private int expiryWarnDays = 7;
}
