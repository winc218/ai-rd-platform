package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.common.BusinessException;
import com.bank.aird.config.CodeGenConcurrencyConfig;
import com.bank.aird.config.CredentialConfig;
import com.bank.aird.dto.credential.CredentialConfigUpdateRequest;
import com.bank.aird.dto.credential.CredentialConfigVO;
import com.bank.aird.entity.User;
import com.bank.aird.enums.IdentityPath;
import com.bank.aird.service.AuditLogService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;
import java.util.Map;

/**
 * 凭据加密 / KMS / 三路径开关配置控制器（对齐 07 §21.6 接口 69）。
 *
 * <p>权限点 {@code system:config}；<b>不含密钥明文</b>（{@code aesKeyRef} 为环境变量名、{@code kmsKeyId} 为密钥 ID）。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class CredentialConfigController extends BaseController {

    private final CredentialConfig credentialConfig;
    private final CodeGenConcurrencyConfig codeGenConcurrencyConfig;
    private final AuditLogService auditLogService;

    public CredentialConfigController(CredentialConfig credentialConfig,
                                      CodeGenConcurrencyConfig codeGenConcurrencyConfig,
                                      AuditLogService auditLogService) {
        this.credentialConfig = credentialConfig;
        this.codeGenConcurrencyConfig = codeGenConcurrencyConfig;
        this.auditLogService = auditLogService;
    }

    /** 69. 读取凭据加密 / KMS / 三路径开关配置。 */
    @GetMapping("/system/credential-config")
    @PreAuthorize("hasAuthority('system:config')")
    public ApiResponse<CredentialConfigVO> getConfig() {
        return ApiResponse.ok(current());
    }

    /** 69. 更新凭据加密 / KMS / 三路径开关配置。 */
    @PutMapping("/system/credential-config")
    @PreAuthorize("hasAuthority('system:config')")
    public ApiResponse<CredentialConfigVO> updateConfig(@RequestBody CredentialConfigUpdateRequest request) {
        if (request == null) {
            throw new BusinessException(400, "请求体不能为空");
        }
        if (request.encryptionMode() != null && !request.encryptionMode().isBlank()) {
            String mode = request.encryptionMode().trim().toUpperCase(Locale.ROOT);
            if (!mode.equals("LOCAL") && !mode.equals("KMS")) {
                throw new BusinessException(400, "非法加密模式: " + request.encryptionMode()
                        + "（合法值：LOCAL / KMS）");
            }
            credentialConfig.setEncryptionMode(mode);
        }
        if (request.aesKeyRef() != null) {
            credentialConfig.setAesKeyRef(request.aesKeyRef().trim());
        }
        if (request.kmsKeyId() != null) {
            credentialConfig.setKmsKeyId(request.kmsKeyId().trim());
        }
        if (request.allowServiceAccountImpersonation() != null) {
            codeGenConcurrencyConfig.setAllowServiceAccountImpersonation(
                    request.allowServiceAccountImpersonation());
        }
        if (request.identityPath() != null && !request.identityPath().isBlank()) {
            codeGenConcurrencyConfig.setIdentityPath(parseIdentityPath(request.identityPath()));
        }

        User user = currentUser();
        auditLogService.log(null, user.getId(), user.getName(), "CREDENTIAL_CONFIG_UPDATE", null, null,
                Map.of("encryptionMode", credentialConfig.normalizedMode(),
                        "aesKeyRef", credentialConfig.getAesKeyRef() == null ? "" : credentialConfig.getAesKeyRef(),
                        "kmsKeyId", credentialConfig.getKmsKeyId() == null ? "" : credentialConfig.getKmsKeyId(),
                        "allowServiceAccountImpersonation",
                        String.valueOf(codeGenConcurrencyConfig.isAllowServiceAccountImpersonation()),
                        "identityPath", String.valueOf(codeGenConcurrencyConfig.getIdentityPath())));
        return ApiResponse.ok(current());
    }

    private CredentialConfigVO current() {
        return new CredentialConfigVO(
                credentialConfig.normalizedMode(),
                credentialConfig.getAesKeyRef(),
                credentialConfig.getKmsKeyId(),
                codeGenConcurrencyConfig.isAllowServiceAccountImpersonation(),
                codeGenConcurrencyConfig.getIdentityPath() == null
                        ? null : codeGenConcurrencyConfig.getIdentityPath().name());
    }

    private IdentityPath parseIdentityPath(String raw) {
        try {
            return IdentityPath.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BusinessException(400, "非法提交身份路径: " + raw
                    + "（合法值：AUTO_PATH_A/FORCE_B/FORCE_C）");
        }
    }
}
