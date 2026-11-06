package com.bank.aird.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * P2-1：调度间隔键绑定校验。
 *
 * <p>{@code MrApprovalPoller}/{@code ClaimReminderScheduler} 的 {@code @Scheduled} 现经
 * {@link ClaimConfig#pollIntervalMs()} / {@link ClaimConfig#remindIntervalMs()} 读取
 * {@code app.claim.poll-interval-minutes} / {@code app.claim.remind-interval-hours}（application.yml）
 * 并换算为毫秒——修改 yml 即真实生效（此前调度器读未定义的 {@code *-ms} 键，恒取默认值）。</p>
 */
@SpringBootTest
class ClaimConfigBindingTest {

    @Autowired
    private ClaimConfig claimConfig;

    @Test
    void pollIntervalMinutesFromYmlConvertedToMs() {
        // application.yml：app.claim.poll-interval-minutes = 10
        assertEquals(10, claimConfig.getPollIntervalMinutes());
        assertEquals(10L * 60_000L, claimConfig.pollIntervalMs());
    }

    @Test
    void remindIntervalHoursFromYmlConvertedToMs() {
        // application.yml：app.claim.remind-interval-hours = 24
        assertEquals(24, claimConfig.getRemindIntervalHours());
        assertEquals(24L * 3_600_000L, claimConfig.remindIntervalMs());
    }
}
