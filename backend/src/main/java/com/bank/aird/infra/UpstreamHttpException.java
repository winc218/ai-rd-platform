package com.bank.aird.infra;

import com.bank.aird.common.BusinessException;

/**
 * 上游（GitLab / GitHub）返回了非 2xx：<b>保留原始 HTTP 状态码</b>，供调用方区分失败性质。
 *
 * <p><b>为什么需要它</b>：{@link BusinessException} 只带业务码，而客户端把上游 4xx 统一映射成
 * 业务码 400（见 {@code GitLabApiClient.upstreamFailure}）。于是「401 凭据无权」与
 * 「404 分支不存在」在调用方看来一模一样——回查链路据此把<b>没权限读仓库</b>报成
 * <b>分支不存在</b>，用户会去改分支名，改到天亮也没用（8081 实测）。</p>
 *
 * <p>这里只补「上游状态码」这一位，业务码/文案/日志行为全部沿用父类，
 * 所以既有的 {@code catch (BusinessException)} 与全局异常处理<b>行为不变</b>。</p>
 */
public class UpstreamHttpException extends BusinessException {

    private final int status;

    /**
     * @param code    对外业务码（与改造前一致：5xx/429 → 503，其余 4xx → 400）
     * @param status  上游原始 HTTP 状态码（401/403/404…）
     * @param message 报错文案（含方法、路径、状态码，不含 token）
     */
    public UpstreamHttpException(int code, int status, String message) {
        super(code, message);
        this.status = status;
    }

    /** 上游原始 HTTP 状态码。 */
    public int status() {
        return status;
    }

    /** 是否属于「凭据无权」这一档（401/403）。 */
    public boolean isAuthorizationFailure() {
        return status == 401 || status == 403;
    }
}
