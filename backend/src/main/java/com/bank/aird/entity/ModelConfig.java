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
    private Integer timeout = 60;

    @Column(nullable = false)
    private Integer maxRetries = 2;

    @Column(nullable = false)
    private Boolean defaultFlag = false;

    @Column(nullable = false)
    private Boolean active = true;
}
