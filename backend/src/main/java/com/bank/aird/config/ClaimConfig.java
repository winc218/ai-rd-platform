package com.bank.aird.config;

import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 认领（approve 卡点）与催办配置（对齐 07 §18 / §19、PRD §4M / §6.7D、接口 63）。
 *
 * <p>配置键前缀以 {@code app.claim.*} 为主，并<b>向后兼容</b>历史 {@code app.codegen.claim-*}
 * 键名（T05 引入的 {@code app.codegen.claim-require-all-repos} 等）——后者作为回退默认值。</p>
 *
 * <p>涵盖：认领门禁开关（{@link #enforce}）、多仓库门槛（{@link #requireAllRepos}）、
 * approve 感知轮询（{@link #pollIntervalMinutes} / {@link #pollBatchSize} / {@link #pollBackoffMaxSeconds}）、
 * 催办（{@link #remindDays} / {@link #remindIntervalHours} / {@link #channels} / {@link #ccAdmin}）。</p>
 */
@Configuration
@Data
public class ClaimConfig {

    /** 是否启用认领卡点强制（默认 true；未 approve 不放行，CE 下由平台侧阻断，60-4）。 */
    @Value("${app.claim.enforce-claim:${app.claim.enforce:true}}")
    private boolean enforce = true;

    /** 连续未 approve 达到该天数触发催办（默认 2 天，PRD §4M.3、#58）。 */
    @Value("${app.codegen.claim-remind-days:${app.claim.remind-days:2}}")
    private int remindDays = 2;

    /** 催办重复频率（小时，默认 24h = 每 1 天一次，PRD §4M.3、#58）。 */
    @Value("${app.codegen.claim-remind-interval-hours:${app.claim.remind-interval-hours:24}}")
    private int remindIntervalHours = 24;

    /** 催办渠道（逗号分隔，多选：IN_APP / EMAIL / IM；PRD §4M.3）。 */
    @Value("${app.claim.channels:IN_APP,EMAIL}")
    private String channels = "IN_APP,EMAIL";

    /** 是否抄送平台管理员 / 需求管理员（PRD §4M.3、#58）。 */
    @Value("${app.claim.cc-admin:true}")
    private boolean ccAdmin = true;

    /** 所需 approve 数（CE 无 required approvals，默认 1，且强校验 approve 人 = 牵头人 #57=A）。 */
    @Value("${app.claim.required-approvals:1}")
    private int requiredApprovals = 1;

    /** 多仓库放行门槛：需全仓库认领（默认 true，#59=A）。 */
    @Value("${app.codegen.claim-require-all-repos:${app.claim.require-all-repos:true}}")
    private boolean requireAllRepos = true;

    // ---------- approve 感知：定时轮询兜底（对齐 07 §18.4） ----------

    /** 是否启用轮询兜底（webhook 首选，轮询兜底；默认 true）。 */
    @Value("${app.claim.poll-enabled:${app.codegen.claim-poll-enabled:true}}")
    private boolean pollEnabled = true;

    /** 轮询间隔（分钟，默认 10，对齐 07 §18.4 / #56）。 */
    @Value("${app.claim.poll-interval-minutes:${app.codegen.claim-poll-interval-minutes:10}}")
    private int pollIntervalMinutes = 10;

    /** 每轮最大 API 调用次数（Redis 令牌桶限流，默认 50）。 */
    @Value("${app.claim.poll-batch-size:${app.codegen.claim-poll-batch-size:50}}")
    private int pollBatchSize = 50;

    /** 指数退避上限（秒，默认 3600 = 1 小时，对齐 07 §18.4）。 */
    @Value("${app.claim.poll-backoff-max-seconds:3600}")
    private int pollBackoffMaxSeconds = 3600;

    /** 轮询首次执行延迟（毫秒，默认 60s；避免应用启动即打 GitLab）。 */
    @Value("${app.claim.poll-initial-delay-ms:60000}")
    private long pollInitialDelayMs = 60_000L;

    // ---------- 催办（对齐 07 §19） ----------

    /** 是否启用自动催办调度（默认 true）。 */
    @Value("${app.claim.remind-enabled:true}")
    private boolean remindEnabled = true;

    /** 催办首次执行延迟（毫秒，默认 60s）。 */
    @Value("${app.claim.remind-initial-delay-ms:60000}")
    private long remindInitialDelayMs = 60_000L;

    /** 催办渠道列表（去空、大写归一）。 */
    public List<String> channelList() {
        List<String> list = new ArrayList<>();
        if (channels == null || channels.isBlank()) {
            return list;
        }
        for (String c : channels.split(",")) {
            String v = c.trim().toUpperCase(Locale.ROOT);
            if (!v.isEmpty()) {
                list.add(v);
            }
        }
        return list;
    }

    /** 轮询间隔（毫秒）。 */
    public long pollIntervalMs() {
        return Math.max(1, pollIntervalMinutes) * 60_000L;
    }

    /** 催办间隔（毫秒）。 */
    public long remindIntervalMs() {
        return Math.max(1, remindIntervalHours) * 3_600_000L;
    }

    /** 催办阈值（毫秒）。 */
    public long remindThresholdMs() {
        return Math.max(0, remindDays) * 86_400_000L;
    }
}
