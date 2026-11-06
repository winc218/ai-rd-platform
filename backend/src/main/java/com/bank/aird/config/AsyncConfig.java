package com.bank.aird.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

/**
 * 异步任务线程池：用于 AI 评审 / 打回重生成 / ⑧ 重跑等耗时操作。
 *
 * <p>打回生成（{@code GenerationOrchestrator}）与既有 AI 评审<b>共池</b>，不新建线程池；
 * 因打回生成可能长时间占用线程（⑤⑥⑦ 多轮），maxPoolSize 由 6 调大到 8，
 * 避免与评审互相饿死（系统设计 §1.3）。</p>
 */
@Configuration
public class AsyncConfig {

    @Bean(name = "aiExecutor")
    public Executor aiExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(8);
        executor.setQueueCapacity(100);
        executor.setThreadNamePrefix("ai-review-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.initialize();
        return executor;
    }
}
