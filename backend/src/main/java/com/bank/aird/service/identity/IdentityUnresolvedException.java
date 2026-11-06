package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.enums.IdentityCheckResult;

/**
 * 提交身份无法解析异常（阻断提交，对齐 07 §16.1 / §16.2 R6 / §16.4）。
 *
 * <p><b>核心约束</b>：牵头人未维护 Git 身份、域校验未通过、凭据缺失/失效等，均抛本异常
 * <b>阻断代码生成</b>，绝不放行未校验身份。</p>
 *
 * <p>继承 {@link BusinessException}（HTTP 409，前端提示"请先维护/绑定"）；携带 {@link IdentityCheckResult}
 * 供调用方区分阻断原因（{@code NOT_MAINTAINED} / {@code CREDENTIAL_MISSING} / {@code CREDENTIAL_INVALID}）。</p>
 */
public class IdentityUnresolvedException extends BusinessException {

    private final IdentityCheckResult checkResult;

    public IdentityUnresolvedException(String message) {
        this(IdentityCheckResult.NOT_MAINTAINED, message);
    }

    public IdentityUnresolvedException(IdentityCheckResult checkResult, String message) {
        super(409, message);
        this.checkResult = checkResult == null ? IdentityCheckResult.NOT_MAINTAINED : checkResult;
    }

    public IdentityCheckResult getCheckResult() {
        return checkResult;
    }
}
