package com.bank.aird.config;

import com.bank.aird.enums.EmbeddingMode;
import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;

/**
 * 仓库检索与推测配置（对齐 07 §6.5 / #36 / #37 / #40）。
 *
 * <p>#36：内网无 embedding → 现网主路径为关键词检索 + 模块路径匹配；{@code embeddingEnabled} 保留预留位，
 * 后续接入 embedding 代码零改动。实际检索实现见 T03。</p>
 */
@Configuration
@Data
public class RepoRetrievalConfig {

    /**
     * 检索模式选择（对齐 07 §6.4）：{@code auto}（探测 embedding）/ {@code vector}（强制向量）/
     * {@code keyword}（强制关键词降级）。#36 现网默认 {@code keyword}（无 embedding）。
     */
    @Value("${app.repo.retrieval.mode:keyword}")
    private String mode = "keyword";

    /** 检索策略：KEYWORD（默认，无 embedding）/ VECTOR。 */
    @Value("${app.repo.retrieval.strategy:KEYWORD}")
    private EmbeddingMode strategy = EmbeddingMode.KEYWORD;

    /** embedding 是否启用（#36 默认 false，仅预留位）。 */
    @Value("${app.repo.retrieval.embedding-enabled:false}")
    private boolean embeddingEnabled = false;

    /** embedding 服务地址（内网 AI 平台提供则填，预留位）。 */
    @Value("${app.repo.embedding.base-url:}")
    private String embeddingBaseUrl = "";

    /** embedding 模型名（预留位）。 */
    @Value("${app.repo.embedding.model:}")
    private String embeddingModel = "";

    /** 推测置信度阈值（#40 默认 0.5；低于阈值仅建议、不落库）。 */
    @Value("${app.repo.retrieval.confidence-threshold:0.5}")
    private BigDecimal confidenceThreshold = new BigDecimal("0.5");

    /** 检索返回片段上限。 */
    @Value("${app.repo.retrieval.top-k:10}")
    private int topK = 10;

    /** 单仓库文件数上限（#37 默认 5 万，超限分批索引）。 */
    @Value("${app.repo.retrieval.max-repo-files:50000}")
    private int maxRepoFiles = 50000;
}
