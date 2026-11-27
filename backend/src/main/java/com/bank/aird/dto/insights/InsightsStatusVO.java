package com.bank.aird.dto.insights;

/**
 * 看板开关探针响应体（{@code GET /api/v1/insights/status}）。
 *
 * <p><b>只承载一个布尔</b>：这个接口的全部意义是让前端在 {@code app.insights.enabled=false} 时
 * 把菜单标成「（已关闭）」。因此它必须<b>不受</b> {@code enabled} 开关约束（否则前端永远拿不到
 * {@code false}），但<b>受权限约束</b>（未登录 401 / 无权限 403），且<b>不泄露任何统计信息</b>。</p>
 *
 * @param enabled 页面开关当前生效值
 */
public record InsightsStatusVO(boolean enabled) {
}
