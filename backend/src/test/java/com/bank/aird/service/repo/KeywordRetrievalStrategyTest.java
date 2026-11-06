package com.bank.aird.service.repo;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoMemoryChunk;
import com.bank.aird.enums.RepoType;
import com.bank.aird.repository.RepoMemoryChunkRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 关键词检索（现网主路径）：keywords 命中 + 模块/文件路径命中 + 摘要参与打分 → TopK；模块范围收敛。
 */
@SpringBootTest
@Transactional
class KeywordRetrievalStrategyTest {

    @Autowired
    private KeywordRetrievalStrategy strategy;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RepoMemoryChunkRepository chunkRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Repo createRepo(String key) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, null));
    }

    private void seed(Long repoId, String modulePath, String filePath, String symbol,
                      String summary, String keywords) {
        RepoMemoryChunk c = new RepoMemoryChunk();
        c.setId(idGenerator.nextId());
        c.setIndexId(idGenerator.nextId());
        c.setRepoId(repoId);
        c.setModulePath(modulePath);
        c.setFilePath(filePath);
        c.setChunkType("CLASS");
        c.setSymbolName(symbol);
        c.setSummary(summary);
        c.setKeywords(keywords);
        c.setContentHash("hash-" + symbol);
        c.setUpdatedAt(Instant.now());
        chunkRepository.save(c);
    }

    @Test
    void scoresAndRanksByKeywordAndPathHits() {
        Repo repo = createRepo("kw");
        seed(repo.getId(), "com.bank.order.pay", "src/main/java/com/bank/order/pay/PayService.java",
                "PayService", "支付处理服务", "支付 pay order service");
        seed(repo.getId(), "com.bank.order.settle", "src/main/java/com/bank/order/settle/SettleService.java",
                "SettleService", "结算服务", "结算 settle order");

        List<RepoRetrievalStrategy.RetrievalHit> hits =
                strategy.retrieve(repo.getId(), null, "支付 pay order", 10);

        assertFalse(hits.isEmpty());
        assertEquals("PayService", hits.get(0).symbolName(), "支付查询应命中 PayService 且排序最前");
        assertTrue(hits.get(0).score() > 0);
        // 摘要参与打分：命中符号名/路径/关键词的得分高于仅路径命中者
        assertTrue(hits.get(0).score() >= hits.get(hits.size() - 1).score());
    }

    @Test
    void topKLimitsResultCount() {
        Repo repo = createRepo("kw-topk");
        for (int i = 0; i < 5; i++) {
            seed(repo.getId(), "com.bank.order.m" + i, "src/main/java/com/bank/order/m" + i + "/Svc" + i + ".java",
                    "Svc" + i, "订单服务" + i, "订单 order service");
        }
        assertEquals(1, strategy.retrieve(repo.getId(), null, "订单 order service", 1).size());
        assertEquals(5, strategy.retrieve(repo.getId(), null, "订单 order service", 10).size());
    }

    @Test
    void scopeFilterPrefersModule() {
        Repo repo = createRepo("kw-scope");
        seed(repo.getId(), "com.bank.order.pay", "src/main/java/com/bank/order/pay/PayService.java",
                "PayService", "支付处理服务", "支付 pay");
        seed(repo.getId(), "com.bank.order.settle", "src/main/java/com/bank/order/settle/SettleService.java",
                "SettleService", "结算服务", "结算 settle");

        List<RepoRetrievalStrategy.RetrievalHit> hits =
                strategy.retrieve(repo.getId(), "com.bank.order.settle", "结算 settle", 10);
        assertFalse(hits.isEmpty());
        assertEquals("SettleService", hits.get(0).symbolName(), "模块范围应收敛到 settle");
    }
}
