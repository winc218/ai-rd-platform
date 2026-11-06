package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.system.DatabaseStatusVO;
import com.bank.aird.service.DatabaseStatusService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 数据库运行状态只读接口（系统管理页「数据库状态」页签的数据源）。
 *
 * <p>对应需求：运营/交付同学在演示转生产时，需要一眼确认「当前连的是 H2 还是 GoldenDB」。
 * 本接口把运行时事实（{@code DatabaseMetaData} / Hikari 池 / Flyway 历史）汇总成一个只读视图。</p>
 *
 * <p><b>【安全红线 · 必读】</b></p>
 * <ol>
 *   <li><b>只读</b>：不提供任何修改连接串/账号的口令入口（切换库只能改环境变量后重启，
 *       页面不提供写能力），因此本类<b>没有</b> POST/PUT/PATCH 方法；</li>
 *   <li><b>脱敏</b>：连接串由 {@link DatabaseStatusService} 统一脱敏，不返回账号口令；</li>
 *   <li><b>权限</b>：与 {@code GET /api/v1/system-config} 完全一致——仅平台管理员
 *       （{@code system:config} 权限点，RBAC 中只有 PLATFORM_ADMIN 拥有）。未登录 401，普通开发人员 403。</li>
 * </ol>
 */
@RestController
@RequestMapping("/api/v1")
public class SystemDbStatusController extends BaseController {

    private final DatabaseStatusService databaseStatusService;

    public SystemDbStatusController(DatabaseStatusService databaseStatusService) {
        this.databaseStatusService = databaseStatusService;
    }

    /**
     * 读取当前数据库运行状态（只读；取值失败的字段返回 {@code null}，不会 500）。
     *
     * @return 数据库状态只读视图
     */
    @GetMapping("/system/db-status")
    @PreAuthorize("hasAuthority('system:config')")
    public ApiResponse<DatabaseStatusVO> dbStatus() {
        return ApiResponse.ok(databaseStatusService.current());
    }
}
