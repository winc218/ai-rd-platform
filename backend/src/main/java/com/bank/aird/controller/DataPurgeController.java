package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.system.PurgePreviewRequest;
import com.bank.aird.dto.system.PurgeRequest;
import com.bank.aird.entity.User;
import com.bank.aird.service.DataPurgeService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 数据维护接口（系统管理页「数据维护」页签的数据源）。
 *
 * <p><b>【危险接口 · 必读】</b></p>
 * <ol>
 *   <li><b>唯一权限</b>：全部方法要求 {@code system:data-purge} 权限点（RBAC 中仅 PLATFORM_ADMIN 拥有），
 *       未登录 401、普通开发人员 403；</li>
 *   <li><b>服务端二次校验</b>：execute 的确认短语与<b>当前登录管理员本人密码</b>均由
 *       {@link DataPurgeService} 再校验一次，前端校验只是体验优化；</li>
 *   <li><b>不吞异常</b>：业务校验失败统一走 {@code BusinessException} → 全局异常处理器 →
 *       {@code {code,message,data}}，前端展示后端 message 原文。</li>
 * </ol>
 */
@RestController
@RequestMapping("/api/v1/system/data-purge")
@PreAuthorize("hasAuthority('system:data-purge')")
public class DataPurgeController extends BaseController {

    private final DataPurgeService dataPurgeService;

    public DataPurgeController(DataPurgeService dataPurgeService) {
        this.dataPurgeService = dataPurgeService;
    }

    /**
     * 各清理域的当前行数明细（只读）。
     *
     * @return 5 个域的行数明细与合计
     */
    @GetMapping("/scope")
    public ApiResponse<Map<String, Object>> scope() {
        return ApiResponse.ok(dataPurgeService.scope());
    }

    /**
     * 预演：只统计所选域将删除的行数，<b>不执行任何删除</b>。
     *
     * @param request 所选域编码
     * @return 所选域的行数明细与合计
     */
    @PostMapping("/preview")
    public ApiResponse<Map<String, Object>> preview(@RequestBody(required = false) PurgePreviewRequest request) {
        return ApiResponse.ok(dataPurgeService.preview(request == null ? null : request.getDomains()));
    }

    /**
     * 执行清除（不可逆）。
     *
     * @param request 域 / 确认短语 / 密码 / 是否备份
     * @param servletRequest 原始请求（取调用方 IP 写入审计）
     * @return 执行回执
     */
    @PostMapping("/execute")
    public ApiResponse<Map<String, Object>> execute(@RequestBody PurgeRequest request,
                                                    HttpServletRequest servletRequest) {
        User operator = currentUser();
        return ApiResponse.ok(dataPurgeService.purge(request, operator, clientIp(servletRequest)));
    }

    /**
     * 恢复演示数据播种（下次重启生效）。
     *
     * @return 操作结果
     */
    @PostMapping("/restore-seed")
    public ApiResponse<Map<String, Object>> restoreSeed() {
        return ApiResponse.ok(dataPurgeService.restoreSeed());
    }

    /**
     * 当前演示数据播种封锁状态（只读）。
     *
     * @return 封锁状态与重启后是否会播种
     */
    @GetMapping("/seed-guard")
    public ApiResponse<Map<String, Object>> seedGuard() {
        return ApiResponse.ok(dataPurgeService.seedGuard());
    }

    /**
     * 取调用方 IP：优先反向代理透传的 X-Forwarded-For 首个地址，回退 remoteAddr。
     *
     * @param request 原始请求
     * @return IP 字符串（取不到返回 "unknown"）
     */
    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        String remote = request.getRemoteAddr();
        return remote == null ? "unknown" : remote;
    }
}
