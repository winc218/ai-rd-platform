package com.bank.aird.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

import okhttp3.OkHttpClient;

/**
 * AI 网关相关 Bean 配置。
 */
@Configuration
public class AiConfig {

    @Bean
    public OkHttpClient okHttpClient() {
        return new OkHttpClient.Builder()
                .connectTimeout(Duration.ofSeconds(30))
                .readTimeout(Duration.ofSeconds(120))
                .writeTimeout(Duration.ofSeconds(30))
                .callTimeout(Duration.ofSeconds(180))
                .build();
    }
}
