package com.bank.aird.service.repo;

import com.bank.aird.enums.EmbeddingMode;

import java.util.List;

/**
 * 仓库上下文检索策略（可插拔，预留接口）。
 *
 * <p>对齐 07 §6.4 / §6.5：有 embedding → 向量检索；无（#36 现网）→ 关键词 + 模块路径匹配降级。
 * <b>本接口仅由 T01 预留，具体实现（VectorRetrievalStrategy / KeywordRetrievalStrategy）在 T03 落地。</b></p>
 */
public interface RepoRetrievalStrategy {

    /** 本策略对应的检索模式。 */
    EmbeddingMode mode();

    /**
     * 在给定范围内按需检索代码片段。
     *
     * @param repoId 仓库 id
     * @param modulePath 模块路径（可空；空表示全仓库范围）
     * @param query 自然语言查询
     * @param topK 返回上限
     * @return 命中片段（按相关度降序）
     */
    List<RetrievalHit> retrieve(Long repoId, String modulePath, String query, int topK);

    /** 检索命中片段。 */
    record RetrievalHit(Long repoId, String modulePath, String filePath, String symbolName,
                        String summary, double score, String reason) {
    }
}
