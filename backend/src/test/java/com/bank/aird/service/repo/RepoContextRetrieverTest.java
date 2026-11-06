package com.bank.aird.service.repo;

import com.bank.aird.config.RepoRetrievalConfig;
import com.bank.aird.enums.EmbeddingMode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 检索门面：模式选择（auto/vector/keyword）+ 无 embedding 静默降级（#36）。
 */
@SpringBootTest
class RepoContextRetrieverTest {

    @Autowired
    private KeywordRetrievalStrategy keywordStrategy;
    @Autowired
    private VectorRetrievalStrategy vectorStrategy;

    private RepoContextRetriever retriever(RepoRetrievalConfig config) {
        return new RepoContextRetriever(List.of(keywordStrategy, vectorStrategy), config);
    }

    @Test
    void keywordIsDefaultAndDegradeWhenNoEmbedding() {
        RepoRetrievalConfig config = new RepoRetrievalConfig();
        // 现网默认 keyword（#36）
        assertEquals(EmbeddingMode.KEYWORD, retriever(config).effectiveMode());

        // auto + 无 embedding → 降级 KEYWORD
        RepoRetrievalConfig auto = new RepoRetrievalConfig();
        auto.setMode("auto");
        auto.setEmbeddingEnabled(false);
        assertEquals(EmbeddingMode.KEYWORD, retriever(auto).effectiveMode());
    }

    @Test
    void autoSelectsVectorWhenEmbeddingAvailable() {
        RepoRetrievalConfig auto = new RepoRetrievalConfig();
        auto.setMode("auto");
        auto.setEmbeddingEnabled(true);
        assertEquals(EmbeddingMode.VECTOR, retriever(auto).effectiveMode());

        RepoRetrievalConfig forced = new RepoRetrievalConfig();
        forced.setMode("vector");
        assertEquals(EmbeddingMode.VECTOR, retriever(forced).effectiveMode());
    }

    @Test
    void retrieveDegradesSilentlyForUnknownRepo() {
        RepoRetrievalConfig config = new RepoRetrievalConfig();
        // 不存在的仓库 → 静默返回空列表，不抛错
        assertTrue(retriever(config).retrieve(888888L, null, "任意查询").isEmpty());
    }
}
