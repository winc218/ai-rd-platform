package com.bank.aird.config;

import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * 个人 Git 凭据加密 / KMS / 代提交配置（对齐 07 §16.3.6 / §21.6 接口 69）。
 *
 * <p><b>加密</b>：AES-256-GCM（JDK 内置 JCE，无新增依赖）；主密钥来源经 {@code encryption-mode}
 * （{@code LOCAL} 本地密钥 / {@code KMS} KMS 托管）。<b>密钥不得硬编码在代码中</b>：本地模式密钥取自
 * {@code aes-key-ref}（环境变量名）或 {@code default-aes-key}（{@code application.yml} 占位，仅供开发/演示）。</p>
 *
 * <p><b>代提交开关</b>（对齐 60-3）：{@code allow-service-account-impersonation} 默认 {@code false}
 * （默认不允许服务账号 push「author 非本人」）；其唯一权威存放点为
 * {@link CodeGenConcurrencyConfig#isAllowServiceAccountImpersonation()}（T01 已落地，避免双源），
 * 凭据配置接口（接口 69）读写亦指向该处。</p>
 */
@Configuration
@Data
public class CredentialConfig {

    /** 加密模式：{@code LOCAL}（本地密钥，默认，开发/Mock 友好）/ {@code KMS}（KMS 托管）。 */
    @Value("${app.credential.encryption-mode:LOCAL}")
    private String encryptionMode = "LOCAL";

    /** 密钥来源引用（环境变量名）；优先于 {@code default-aes-key}。<b>生产唯一合规来源</b>，示例：{@code AES_KEY_REF}。 */
    @Value("${app.credential.aes-key-ref:}")
    private String aesKeyRef = "";

    /**
     * 本地默认密钥（Base64/明文，须 16/24/32 字节）。
     *
     * <p><b>仅 dev/test 生效</b>（{@code application.yml} 默认留空）。生产环境必须经 {@code aes-key-ref}
     * 指向的环境变量（如 {@code AES_KEY_REF}）注入强随机密钥；<b>非 dev/test 且未提供外部密钥时，
     * {@link com.bank.aird.service.identity.LocalAesKeyProvider} 将 fail-closed（启动即失败）</b>。
     * 长度不足（非 16/24/32 字节）将<b>直接拒绝</b>，不再静默补零。</p>
     */
    @Value("${app.credential.default-aes-key:}")
    private String defaultAesKey = "";

    /** KMS 主密钥 ID（{@code encryption-mode=KMS} 时使用；未接入 KMS 时给出明确阻断）。 */
    @Value("${app.credential.kms-key-id:}")
    private String kmsKeyId = "";

    /** 凭据到期预警阈值（天，PRD §4L.5 C4；默认 7）。 */
    @Value("${app.credential.expiry-warn-days:7}")
    private int expiryWarnDays = 7;

    /** 加密模式归一（大写）。 */
    public String normalizedMode() {
        return encryptionMode == null ? "LOCAL" : encryptionMode.trim().toUpperCase(java.util.Locale.ROOT);
    }

    public boolean isKmsMode() {
        return "KMS".equals(normalizedMode());
    }
}
