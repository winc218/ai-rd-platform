package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.CredentialConfig;
import org.springframework.stereotype.Component;

/**
 * KMS 托管密钥提供者（待接入，对齐 07 §16.3.6 / §0.5.2）。
 *
 * <p>CE / 开发环境无 KMS。当 {@code app.credential.encryption-mode=KMS} 且本提供者被选用时，
 * <b>给出明确阻断</b>（不静默降级），提示改回 LOCAL 或接入行内 KMS（{@code app.credential.kms-key-id}）。</p>
 */
@Component
public class KmsAesKeyProvider implements AesKeyProvider {

    private final CredentialConfig credentialConfig;

    public KmsAesKeyProvider(CredentialConfig credentialConfig) {
        this.credentialConfig = credentialConfig;
    }

    @Override
    public byte[] aesKey() {
        String keyId = credentialConfig.getKmsKeyId();
        throw new BusinessException(500,
                "KMS 托管密钥未接入（app.credential.encryption-mode=KMS，kms-key-id="
                        + (keyId == null || keyId.isBlank() ? "<未配置>" : keyId)
                        + "）。请接入行内 KMS 或改回 app.credential.encryption-mode=LOCAL。");
    }

    @Override
    public String mode() {
        return "KMS";
    }
}
