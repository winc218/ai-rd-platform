package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.config.ClaimConfig;
import com.bank.aird.dto.claim.ClaimConfigRequest;
import com.bank.aird.dto.claim.ClaimConfigVO;
import com.bank.aird.service.AuditLogService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 认领 / 催办参数配置控制器（对齐 07 §21.4 接口 63、PRD §6.7D）。
 *
 * <p>权限点 {@code system:config}；配置项对齐 {@link ClaimConfig}（enforceClaim / remindDays /
 * remindIntervalHours / channels / ccAdmin / requiredApprovals / requireAllRepos）。</p>
 *
 * <p><b>实现说明</b>：当前无 claim 专属配置表，PUT 为<b>运行时内存更新</b>（重启回退 {@code application.yml}），
 * 每次更新写 {@code AuditLog} 留痕。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class ClaimConfigController extends BaseController {

    private final ClaimConfig claimConfig;
    private final AuditLogService auditLogService;

    public ClaimConfigController(ClaimConfig claimConfig, AuditLogService auditLogService) {
        this.claimConfig = claimConfig;
        this.auditLogService = auditLogService;
    }

    /** 63. 读取认领/催办配置。 */
    @GetMapping("/system/claim-config")
    @PreAuthorize("hasAuthority('system:config')")
    public ApiResponse<ClaimConfigVO> get() {
        return ApiResponse.ok(ClaimConfigVO.of(claimConfig));
    }

    /** 63. 更新认领/催办配置（部分更新，null 项不改）。 */
    @PutMapping("/system/claim-config")
    @PreAuthorize("hasAuthority('system:config')")
    public ApiResponse<ClaimConfigVO> update(@RequestBody ClaimConfigRequest request) {
        ClaimConfigVO before = ClaimConfigVO.of(claimConfig);
        if (request != null) {
            if (request.enforceClaim() != null) {
                claimConfig.setEnforce(request.enforceClaim());
            }
            if (request.remindDays() != null) {
                claimConfig.setRemindDays(request.remindDays());
            }
            if (request.remindIntervalHours() != null) {
                claimConfig.setRemindIntervalHours(request.remindIntervalHours());
            }
            if (request.channels() != null) {
                claimConfig.setChannels(String.join(",", request.channels()));
            }
            if (request.ccAdmin() != null) {
                claimConfig.setCcAdmin(request.ccAdmin());
            }
            if (request.requiredApprovals() != null) {
                claimConfig.setRequiredApprovals(request.requiredApprovals());
            }
            if (request.requireAllRepos() != null) {
                claimConfig.setRequireAllRepos(request.requireAllRepos());
            }
        }
        ClaimConfigVO after = ClaimConfigVO.of(claimConfig);
        auditLogService.log(null, currentUserId(), currentUser().getName(), "CLAIM_CONFIG_UPDATE",
                null, null, Map.of("before", before, "after", after));
        return ApiResponse.ok(after);
    }
}
