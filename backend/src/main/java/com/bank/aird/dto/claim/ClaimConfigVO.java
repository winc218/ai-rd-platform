package com.bank.aird.dto.claim;

import com.bank.aird.config.ClaimConfig;

import java.util.List;

/**
 * 认领 / 催办配置视图（对齐 07 §21.4 接口 63）。
 */
public record ClaimConfigVO(
        boolean enforceClaim,
        int remindDays,
        int remindIntervalHours,
        List<String> channels,
        boolean ccAdmin,
        int requiredApprovals,
        boolean requireAllRepos,
        boolean pollEnabled,
        int pollIntervalMinutes,
        int pollBatchSize) {

    public static ClaimConfigVO of(ClaimConfig c) {
        return new ClaimConfigVO(c.isEnforce(), c.getRemindDays(), c.getRemindIntervalHours(),
                c.channelList(), c.isCcAdmin(), c.getRequiredApprovals(),
                c.isRequireAllRepos(), c.isPollEnabled(), c.getPollIntervalMinutes(),
                c.getPollBatchSize());
    }
}
