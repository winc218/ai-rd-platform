package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.codegen.CodegenConfigUpdateRequest;
import com.bank.aird.dto.codegen.CodegenConfigVO;
import com.bank.aird.entity.User;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.codegen.CodeGenConfigService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 代码生成系统配置控制器（对齐 07 §9.7 接口 44）。
 *
 * <p>统一读写 T01~T04 已落地配置键：最大并发数、GitLab 连接（url/token/mock）、embedding 开关、
 * 检索模式、提交身份路径（A/B/C）、多仓库策略、回退节点、重试次数上限。权限点 {@code system:config}。</p>
 *
 * <p><b>敏感项</b>：GitLab token / webhook secret 掩码返回，不明文回显；写入空值表示保持原值。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class CodeGenConfigController extends BaseController {

    private final CodeGenConfigService codeGenConfigService;
    private final AuditLogService auditLogService;

    public CodeGenConfigController(CodeGenConfigService codeGenConfigService,
                                   AuditLogService auditLogService) {
        this.codeGenConfigService = codeGenConfigService;
        this.auditLogService = auditLogService;
    }

    /** 44. 读取代码生成系统配置（敏感项掩码）。 */
    @GetMapping("/system/codegen-config")
    @PreAuthorize("hasAuthority('system:config')")
    public ApiResponse<CodegenConfigVO> getConfig() {
        return ApiResponse.ok(codeGenConfigService.get());
    }

    /** 44. 更新代码生成系统配置（敏感项不明文回显；空值保持原值；成功后立即落库）。 */
    @PutMapping("/system/codegen-config")
    @PreAuthorize("hasAuthority('system:config')")
    public ApiResponse<CodegenConfigVO> updateConfig(@RequestBody CodegenConfigUpdateRequest request) {
        User user = currentUser();
        boolean saBefore = codeGenConfigService.get().allowServiceAccountImpersonation() != null
                && codeGenConfigService.get().allowServiceAccountImpersonation();
        // 【P1-3】传入操作人上下文：敏感开关（服务账号代提交）的开启/关闭由服务层强制写审计（含前后值 + 授权留痕）
        CodegenConfigVO updated = codeGenConfigService.update(request, user.getId(), user.getName());
        // 配置变更为系统级操作：写审计日志（requirementId 为空），不落任何明文密钥
        boolean saAfter = updated.allowServiceAccountImpersonation() != null
                && updated.allowServiceAccountImpersonation();
        auditLogService.log(null, user.getId(), user.getName(), "CODEGEN_CONFIG_UPDATE",
                null, null, Map.of(
                        "maxConcurrency", updated.maxConcurrency(),
                        "multiRepoStrategy", String.valueOf(updated.multiRepoStrategy()),
                        "identityPath", String.valueOf(updated.identityPath()),
                        "retrievalMode", String.valueOf(updated.retrievalMode()),
                        "allowServiceAccountImpersonation", saAfter,
                        "allowServiceAccountImpersonationBefore", saBefore));
        return ApiResponse.ok(updated);
    }

    /**
     * 44b. 删除落库配置，回落 {@code application.yml} 默认值（「恢复默认」）。
     *
     * <p>没有这个入口，一旦在界面里录错值就无法自证：接口永远显示那个错值，而库里那行也没人能看见。
     * 删除后立即生效（内存同步回到基线），不需要重启。</p>
     */
    @DeleteMapping("/system/codegen-config/persisted")
    @PreAuthorize("hasAuthority('system:config')")
    public ApiResponse<CodegenConfigVO> resetPersistedConfig() {
        User user = currentUser();
        codeGenConfigService.resetPersisted(user.getId(), user.getName());
        return ApiResponse.ok(codeGenConfigService.get());
    }
}
