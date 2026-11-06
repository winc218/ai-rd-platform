package com.bank.aird.config;

import com.bank.aird.enums.EmbeddingMode;
import com.bank.aird.enums.IdentityPath;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 增量配置默认值：检索降级（#36）/ 置信度阈值 0.5（#40）/ 仓库文件上限 5 万（#37）/
 * 提交身份路径默认 A（v10.0）/ 全仓库认领放行（#59=A）/ 多仓库策略严格 STRICT（#34=C）。
 */
class RepoConfigDefaultsTest {

    @Test
    void retrievalDefaults() {
        RepoRetrievalConfig c = new RepoRetrievalConfig();
        assertEquals(EmbeddingMode.KEYWORD, c.getStrategy());
        assertFalse(c.isEmbeddingEnabled());
        assertEquals(0, new BigDecimal("0.5").compareTo(c.getConfidenceThreshold()));
        assertEquals(10, c.getTopK());
        assertEquals(50000, c.getMaxRepoFiles());
    }

    @Test
    void codegenDefaults() {
        CodeGenConcurrencyConfig c = new CodeGenConcurrencyConfig();
        assertEquals(4, c.getMaxConcurrency());
        assertEquals(100, c.getQueueCapacity());
        assertEquals(IdentityPath.AUTO_PATH_A, c.getIdentityPath());
        assertFalse(c.isAllowServiceAccountImpersonation());
        assertTrue(c.isClaimRequireAllRepos());
        assertEquals("STRICT", c.getMultiRepoSubmitStrategy());
    }
}
