package com.bank.aird.dto.claim;

import java.util.List;

/**
 * 认领 / 催办配置更新请求（对齐 07 §21.4 接口 63）。
 *
 * <p>字段均为<b>可空</b>：{@code null} 表示不修改该项（部分更新）。</p>
 */
public record ClaimConfigRequest(
        Boolean enforceClaim,
        Integer remindDays,
        Integer remindIntervalHours,
        List<String> channels,
        Boolean ccAdmin,
        Integer requiredApprovals,
        Boolean requireAllRepos) {
}
