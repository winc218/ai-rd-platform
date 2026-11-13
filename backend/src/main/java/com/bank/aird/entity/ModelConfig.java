package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.math.BigDecimal;

/**
 * AI 模型接入配置（OpenAI 兼容接口）。
 */
@Data
@Entity
@Table(name = "model_config")
public class ModelConfig {
    @Id
    private Long id;

    @Column(nullable = false, length = 64)
    private String name;

    private String baseUrl;
    private String apiKeyEnc;
    private String model;

    @Column(nullable = false)
    private BigDecimal temperature = new BigDecimal("0.30");

    @Column(nullable = false)
    private Boolean supportsJsonSchema = true;

    @Column(nullable = false)
    /**
     * 读/写/调用超时（秒）。
     *
     * <p><b>为什么默认 60 提到 180（v1.2 真实验证）</b>：{@code deepseek-flash} 是推理模型，
     * 生成一份 10 章节 SRS 实测需要 <b>74.5 秒</b>（其中 5817 token 是思维链）。60 秒会在
     * 模型仍在推理时切断连接，上游返回残缺响应（没有 {@code choices}），表现为
     * 「模型服务响应里没有 choices，无法解析」——看起来像解析 bug，实际是超时太短。</p>
     */
    private Integer timeout = 300;

    @Column(nullable = false)
    private Integer maxRetries = 2;

    @Column(nullable = false)
    private Boolean defaultFlag = false;

    @Column(nullable = false)
    private Boolean active = true;
}
