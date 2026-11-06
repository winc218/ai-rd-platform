package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.system.SystemRuntimeConfigVO;
import com.bank.aird.service.SystemConfigService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 系统运行配置只读接口（系统管理页「平台接入与策略」5 张只读卡的数据源）。
 *
 * <p>对应原型系统管理页 9 张卡中后端尚未提供的 5 张：基础设施接入、并发控制、Webhook 配置、
 * 向量检索、仓库索引策略。已有 4 张卡（AI 模型 / 用户 / 角色 / 菜单权限树）与代码生成配置页
 * （GitLab 连接 / 提交身份 / 提交身份路径 / 凭据加密）保持原样，本次不改。</p>
 *
 * <p><b>【安全红线 · 必读】本接口为只读白名单，禁止扩展为返回任意配置：</b>
 * 返回值由 {@link SystemRuntimeConfigVO} 逐字段显式构造，不得改为返回
 * {@code Environment} / {@code @ConfigurationProperties} 对象 / 任意 Map；
 * 不得新增 {@code *secret*}、{@code *password*}、{@code *token*}、{@code *access-key*}、
 * {@code *secret-key*}、{@code AES_KEY_REF} 等敏感字段，敏感项只能用布尔或枚举表达。</p>
 *
 * <p><b>权限</b>：仅平台管理员（{@code system:config} 权限点，RBAC 中仅 PLATFORM_ADMIN 角色拥有）。
 * 未登录 401，普通开发人员 403。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class SystemConfigController extends BaseController {

    private final SystemConfigService systemConfigService;

    public SystemConfigController(SystemConfigService systemConfigService) {
        this.systemConfigService = systemConfigService;
    }

    /**
     * 读取当前生效的 5 组系统配置（只读，白名单字段）。
     *
     * @return 5 组配置的只读视图
     */
    @GetMapping("/system-config")
    @PreAuthorize("hasAuthority('system:config')")
    public ApiResponse<SystemRuntimeConfigVO> systemConfig() {
        return ApiResponse.ok(systemConfigService.current());
    }
}
