package com.bank.aird.service.repo;

import com.bank.aird.config.RepoRetrievalConfig;
import com.bank.aird.enums.EmbeddingMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 仓库上下文检索门面（可插拔，对齐 07 §6.4 / §6.5）。
 *
 * <p>按 {@code app.repo.retrieval.mode}（{@code auto|vector|keyword}）选择策略：
 * {@code auto} 时探测 {@code app.repo.embedding.enabled} → 不可用则降级 KEYWORD。
 * <b>降级必须静默可用，不抛错</b>（#36：无 embedding ≠ 记忆/检索不可用）。</p>
 */
@Component
public class RepoContextRetriever {

    private static final Logger log = LoggerFactory.getLogger(RepoContextRetriever.class);

    private final Map<EmbeddingMode, RepoRetrievalStrategy> strategies = new HashMap<>();
    private final RepoRetrievalConfig retrievalConfig;

    public RepoContextRetriever(List<RepoRetrievalStrategy> strategyList,
                                RepoRetrievalConfig retrievalConfig) {
        this.retrievalConfig = retrievalConfig;
        for (RepoRetrievalStrategy s : strategyList) {
            strategies.put(s.mode(), s);
        }
    }

    /** 当前生效的检索模式（已应用降级）。 */
    public EmbeddingMode effectiveMode() {
        String mode = retrievalConfig.getMode() == null
                ? "auto" : retrievalConfig.getMode().trim().toLowerCase(Locale.ROOT);
        return switch (mode) {
            case "vector" -> EmbeddingMode.VECTOR;
            case "keyword" -> EmbeddingMode.KEYWORD;
            // auto（默认）：探测 embedding 可用性 → VECTOR；否则降级 KEYWORD
            default -> retrievalConfig.isEmbeddingEnabled() ? EmbeddingMode.VECTOR : EmbeddingMode.KEYWORD;
        };
    }

    /** 按 TopK=配置值检索（默认 10）。 */
    public List<RepoRetrievalStrategy.RetrievalHit> retrieve(Long repoId, String modulePath, String query) {
        return retrieve(repoId, modulePath, query, retrievalConfig.getTopK());
    }

    /**
     * 按需检索（降级静默可用）。
     *
     * @return 命中片段（永不抛错；无可检索数据时返回空列表）
     */
    public List<RepoRetrievalStrategy.RetrievalHit> retrieve(Long repoId, String modulePath,
                                                             String query, int topK) {
        RepoRetrievalStrategy strategy = strategies.get(effectiveMode());
        if (strategy == null) {
            strategy = strategies.get(EmbeddingMode.KEYWORD);
        }
        if (strategy == null) {
            return List.of();
        }
        try {
            return strategy.retrieve(repoId, modulePath, query, topK);
        } catch (Exception e) {
            // 静默降级：任一策略异常均回退关键词，保证功能可用
            log.warn("检索策略{}失败，降级关键词：{}", strategy.mode(), e.getMessage());
            RepoRetrievalStrategy fallback = strategies.get(EmbeddingMode.KEYWORD);
            if (fallback != null && fallback != strategy) {
                try {
                    return fallback.retrieve(repoId, modulePath, query, topK);
                } catch (Exception ex) {
                    log.warn("关键词检索失败，返回空：{}", ex.getMessage());
                }
            }
            return List.of();
        }
    }

    /** 指定策略检索（供单测直接验证某策略；不参与模式选择）。 */
    public List<RepoRetrievalStrategy.RetrievalHit> retrieveWith(EmbeddingMode mode, Long repoId,
                                                                 String modulePath, String query, int topK) {
        RepoRetrievalStrategy strategy = strategies.get(mode);
        if (strategy == null) {
            return List.of();
        }
        return strategy.retrieve(repoId, modulePath, query, topK);
    }
}
