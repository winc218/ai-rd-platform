package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.CodeGenConcurrencyConfig;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.config.RepoRetrievalConfig;
import com.bank.aird.dto.codegen.CodegenConfigUpdateRequest;
import com.bank.aird.dto.codegen.CodegenConfigVO;
import com.bank.aird.enums.EmbeddingMode;
import com.bank.aird.enums.IdentityPath;
import com.bank.aird.repository.CodegenConfigRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T05 代码生成系统配置（接口 44）：
 * 读写关键配置项 + <b>敏感项（GitLab token / webhook secret）不明文回显</b>；空值保持原值。
 * <b>P1-3</b>：服务账号代提交开关（60-3）开启须特例授权信息，默认保持 false。
 *
 * <p>因配置为进程内单例，测试前后对相关 {@code @Configuration} 字段做快照/还原，避免跨测试污染。</p>
 */
@SpringBootTest
class CodeGenConfigServiceTest {

    @Autowired
    private CodeGenConfigService service;
    @Autowired
    private GitLabConfig gitLabConfig;
    @Autowired
    private RepoRetrievalConfig repoRetrievalConfig;
    @Autowired
    private CodeGenConcurrencyConfig codeGenConcurrencyConfig;
    @Autowired
    private CodegenConfigRepository codegenConfigRepository;

    // 快照
    private int maxConcurrency;
    private String multiRepoSubmitStrategy;
    private String gitlabToken;
    private String gitlabEndpoint;
    private boolean gitlabMock;
    private boolean embeddingEnabled;
    private String retrievalMode;
    private EmbeddingMode retrievalStrategy;
    private IdentityPath identityPath;
    private boolean allowServiceAccountImpersonation;
    private String serviceAccountAuthorizationRef;
    private boolean claimRequireAllRepos;

    @BeforeEach
    void snapshot() {
        maxConcurrency = codeGenConcurrencyConfig.getMaxConcurrency();
        multiRepoSubmitStrategy = codeGenConcurrencyConfig.getMultiRepoSubmitStrategy();
        gitlabToken = gitLabConfig.getToken();
        gitlabEndpoint = gitLabConfig.getEndpoint();
        gitlabMock = gitLabConfig.isMock();
        embeddingEnabled = repoRetrievalConfig.isEmbeddingEnabled();
        retrievalMode = repoRetrievalConfig.getMode();
        retrievalStrategy = repoRetrievalConfig.getStrategy();
        identityPath = codeGenConcurrencyConfig.getIdentityPath();
        allowServiceAccountImpersonation = codeGenConcurrencyConfig.isAllowServiceAccountImpersonation();
        serviceAccountAuthorizationRef = codeGenConcurrencyConfig.getServiceAccountAuthorizationRef();
        claimRequireAllRepos = codeGenConcurrencyConfig.isClaimRequireAllRepos();
    }

    /**
     * v1.3 起 {@code update()} 会落库（{@code codegen_config}），用例之间必须清掉，
     * 否则后创建 Spring 上下文的其它测试类会 {@code @PostConstruct} 载入这里的值——
     * 那正是本仓反复出现过的「跨测试污染」。
     */
    @AfterEach
    void clearPersisted() {
        codegenConfigRepository.deleteAll();
    }

    @AfterEach
    void restore() {
        codeGenConcurrencyConfig.setMaxConcurrency(maxConcurrency);
        codeGenConcurrencyConfig.setMultiRepoSubmitStrategy(multiRepoSubmitStrategy);
        codeGenConcurrencyConfig.setIdentityPath(identityPath);
        // 【T10 修复】updateAppliesCoreConfigKeys 会写入 allow-service-account-impersonation=true / claim-require-all-repos，
        // 而 CodeGenConcurrencyConfig 为进程内单例，原快照/还原遗漏这两项 → 污染后续测试的提交身份路径选择。
        // 此处补齐还原（不改变任何断言，仅修复跨测试污染）。P1-3 追加 serviceAccountAuthorizationRef 还原。
        codeGenConcurrencyConfig.setAllowServiceAccountImpersonation(allowServiceAccountImpersonation);
        codeGenConcurrencyConfig.setServiceAccountAuthorizationRef(serviceAccountAuthorizationRef);
        codeGenConcurrencyConfig.setClaimRequireAllRepos(claimRequireAllRepos);
        gitLabConfig.setToken(gitlabToken);
        gitLabConfig.setEndpoint(gitlabEndpoint);
        gitLabConfig.setMock(gitlabMock);
        repoRetrievalConfig.setEmbeddingEnabled(embeddingEnabled);
        repoRetrievalConfig.setMode(retrievalMode);
        repoRetrievalConfig.setStrategy(retrievalStrategy);
    }

    @Test
    void sensitiveValuesAreMaskedNeverPlaintext() {
        String secret = "glpat-supersecret-abcd1234";
        service.update(new CodegenConfigUpdateRequest(null, null, null, null,
                new CodegenConfigUpdateRequest.GitlabUpdate(null, null, null, secret, "whsec-xyz9876",
                        null, null),
                null, null, null, null, null, null, null, null, null, null));

        CodegenConfigVO vo = service.get();
        assertNotEquals(secret, vo.gitlab().tokenMasked(), "token 不得明文回显");
        assertEquals("****1234", vo.gitlab().tokenMasked());
        assertEquals("****9876", vo.gitlab().webhookSecretMasked());
        // 掩码工具单测
        assertEquals("", CodeGenConfigService.mask(null));
        assertEquals("", CodeGenConfigService.mask("  "));
        assertEquals("****", CodeGenConfigService.mask("abc"));
    }

    @Test
    void blankSensitiveInputKeepsOriginal() {
        service.update(new CodegenConfigUpdateRequest(null, null, null, null,
                new CodegenConfigUpdateRequest.GitlabUpdate(null, null, null, "keep-me-9988", null, null, null),
                null, null, null, null, null, null, null, null, null, null));
        String afterFirst = service.get().gitlab().tokenMasked();

        // 传入空串 / null → 保持原值，不被掩码串覆盖
        service.update(new CodegenConfigUpdateRequest(null, null, null, null,
                new CodegenConfigUpdateRequest.GitlabUpdate(null, null, null, "", null, null, null),
                null, null, null, null, null, null, null, null, null, null));
        assertEquals(afterFirst, service.get().gitlab().tokenMasked());
        assertEquals("****9988", afterFirst);
    }

    @Test
    void updateAppliesCoreConfigKeys() {
        // P1-3：开启服务账号代提交须提供特例授权信息（authorizationRef）
        service.update(new CodegenConfigUpdateRequest(2, 50, 600, null, null,
                true, "vector", "VECTOR", "FORCE_B", true, true, "INDEPENDENT",
                "CODE_GEN", 5, "授权人:安全委员会;授权时间:2026-01-01;范围:repoX"));

        CodegenConfigVO vo = service.get();
        assertEquals(2, vo.maxConcurrency());
        assertEquals(50, vo.queueCapacity());
        assertEquals(600, vo.lockTtlSeconds());
        assertTrue(vo.embeddingEnabled());
        assertEquals("vector", vo.retrievalMode());
        assertEquals("VECTOR", vo.retrievalStrategy());
        assertEquals("FORCE_B", vo.identityPath());
        assertTrue(vo.allowServiceAccountImpersonation());
        assertEquals("授权人:安全委员会;授权时间:2026-01-01;范围:repoX", vo.serviceAccountAuthorizationRef(),
                "开启同时留存特例授权信息");
        assertTrue(vo.claimRequireAllRepos());
        assertEquals("INDEPENDENT", vo.multiRepoStrategy());
        assertEquals("CODE_GEN", vo.rejectRollbackNode());
        assertEquals(5, vo.retryDefault());
        // 多仓库策略写入生效于并发配置（跨仓库协调器读取源）
        assertEquals("INDEPENDENT", codeGenConcurrencyConfig.getMultiRepoSubmitStrategy());
        assertFalse(service.get().gitlab().mock() == null);
    }

    @Test
    void enablingServiceAccountImpersonationRequiresAuthorizationRef() {
        // 前置：默认关闭
        codeGenConcurrencyConfig.setAllowServiceAccountImpersonation(false);
        codeGenConcurrencyConfig.setServiceAccountAuthorizationRef("");

        // 仅置 true、无授权留痕 → 拒绝（400），开关保持 false
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.update(new CodegenConfigUpdateRequest(null, null, null, null, null,
                        null, null, null, null, true, null, null, null, null, null)),
                "开启服务账号代提交须提供特例授权信息");
        assertTrue(e.getMessage().contains("authorizationRef"), "提示必填 authorizationRef");
        assertFalse(codeGenConcurrencyConfig.isAllowServiceAccountImpersonation(),
                "校验失败后开关保持默认 false");
        assertFalse(service.get().allowServiceAccountImpersonation());
    }

    @Test
    void disablingServiceAccountImpersonationClearsAuthorizationRef() {
        // 先开启（带授权）
        service.update(new CodegenConfigUpdateRequest(null, null, null, null, null,
                null, null, null, null, true, null, null, null, null, "授权人:X;范围:Y"));
        assertTrue(service.get().allowServiceAccountImpersonation());

        // 关闭 → 清空授权留痕，回到 fail-closed 默认
        service.update(new CodegenConfigUpdateRequest(null, null, null, null, null,
                null, null, null, null, false, null, null, null, null, null));
        assertFalse(service.get().allowServiceAccountImpersonation());
        assertEquals("", service.get().serviceAccountAuthorizationRef(), "关闭后清空特例授权留痕");
    }
}
