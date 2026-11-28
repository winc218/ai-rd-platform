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
        // 必须早于任何 H2 连接：注册 wr: 文件系统前缀，跳过 Files.isWritable 的可写性探测。
        // 成因与边界见 com.bank.aird.config.H2WritablePathBootstrap 的类注释。
        com.bank.aird.config.H2WritablePathBootstrap.register();
        SpringApplication.run(AirdApplication.class, args);
    }
}
