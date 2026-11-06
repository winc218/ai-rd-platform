package com.bank.aird;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 需求端到端 AI 研发交付平台启动入口。
 *
 * <p>{@code @EnableScheduling} 用于认领 approve 感知的轮询兜底（{@code MrApprovalPoller}）与
 * 催办调度（{@code ClaimReminderScheduler}）（对齐 07 §18.4 / §19.1）。</p>
 */
@SpringBootApplication
@EnableAsync
@EnableScheduling
public class AirdApplication {

    public static void main(String[] args) {
        SpringApplication.run(AirdApplication.class, args);
    }
}
