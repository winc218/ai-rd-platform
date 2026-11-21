package com.bank.aird.service.codegen;

import com.bank.aird.config.CodeGenConcurrencyConfig;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.config.RepoRetrievalConfig;
import com.bank.aird.dto.codegen.CodegenConfigUpdateRequest;
import com.bank.aird.dto.codegen.CodegenConfigVO;
import com.bank.aird.entity.CodegenConfig;
import com.bank.aird.repository.CodegenConfigRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.identity.CredentialCryptoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 代码生成配置<b>落库</b>的行为断言（v1.3）：改完重启还在、库里没有明文密钥、坏数据不炸启动、能恢复默认。
 *
 * <p><b>要守的那条线</b>：{@code CodeGenConfigService.update()} 原来只改内存字段，没有任何 save，
 * 于是「系统配置 → 代码生成配置」里改的 GitLab 地址与 mock 开关<b>重启即失效</b>，
 * 静默回到 {@code application.yml}（{@code mock=true}、{@code endpoint} 空）。
 * 用户因此把一次 mock 数据当成了真实数据——界面能改、却留不住，是最坏的一种「看起来配置过了」。</p>
 *
 * <p><b>「重启」怎么模拟</b>：{@code @PostConstruct} 是真正要验的那一步，所以不能直接调
 * {@code reloadFromPersisted()}（那样把加载逻辑删了用例照样绿）。这里起一个<b>微型 Spring 上下文</b>：
 * 只注册服务及其依赖，让 Spring 自己走完整生命周期（含 {@code @PostConstruct}），
 * 于是「重启后配置还在」是真的在验重启路径。</p>
 */
@SpringBootTest
class CodeGenConfigPersistenceTest {

    @Autowired
    private CodeGenConfigService service;
    @Autowired
    private CodegenConfigRepository repository;
    @Autowired
    private CredentialCryptoService cryptoService;
    @Autowired
    private AuditLogService auditLogService;

    /** 每条用例前后都回到 {@code application.yml} 基线并清空库，避免污染同上下文里的其它用例。 */
    @BeforeEach
    void resetBefore() {
        service.resetPersisted(null, "SYSTEM");
    }

    @AfterEach
    void resetAfter() {
        service.resetPersisted(null, "SYSTEM");
    }

    // ---------- 「重启」用的微型上下文 ----------

    /** 起一个只含配置服务及其依赖的上下文（Spring 生命周期完整，{@code @PostConstruct} 会执行）。 */
    private AnnotationConfigApplicationContext startFreshContext() {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        Map<String, Object> ymlDefaults = new HashMap<>();
        ymlDefaults.put("app.codegen.retry-default", "3");
        ymlDefaults.put("app.codegen.lock-store", "memory");
        ymlDefaults.put("app.codegen.reject-rollback-node", "AUTO_BY_DEFECT");
        ctx.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("test-yml-defaults", ymlDefaults));
        ctx.registerBean(PropertySourcesPlaceholderConfigurer.class);
        ctx.registerBean(GitLabConfig.class);
        ctx.registerBean(RepoRetrievalConfig.class);
        ctx.registerBean(CodeGenConcurrencyConfig.class);
        ctx.registerBean(AuditLogService.class, () -> auditLogService);
        ctx.registerBean(CodegenConfigRepository.class, () -> repository);
        ctx.registerBean(CredentialCryptoService.class, () -> cryptoService);
        ctx.register(CodeGenConfigService.class);
        ctx.refresh();
        return ctx;
    }

    // ---------- 1. 重启后配置仍在（本轮的核心理由） ----------

    @Test
    void persistedConfigSurvivesRestart() {
        service.update(new CodegenConfigUpdateRequest(7, null, null, null,
                new CodegenConfigUpdateRequest.GitlabUpdate(false, false, "http://gitlab.real:8080",
                        "glpat-plain-restart-9999", "whsec-plain-restart-8888", "main", 30),
                null, null, null, null, null, null, null, null, null, null));
        assertEquals(7, service.get().maxConcurrency());

        try (AnnotationConfigApplicationContext ctx = startFreshContext()) {
            CodeGenConfigService restarted = ctx.getBean(CodeGenConfigService.class);
            CodegenConfigVO cfg = restarted.get();

            assertEquals(7, cfg.maxConcurrency(),
                    "重启后应仍是库里的值（application.yml 默认是 4）");
            assertEquals(Boolean.FALSE, cfg.gitlab().mock(),
                    "mock 开关必须留得住——正是这一项被静默重置为 true，才让人把 mock 数据当真实数据");
            assertEquals("http://gitlab.real:8080", cfg.gitlab().endpoint(),
                    "GitLab 地址必须留得住");
            assertEquals(Boolean.TRUE, cfg.configLoadedFromDb(),
                    "成功从库读入时必须如实置 true（界面据此判断「用的是库里的配置」）");

            // 敏感项能解回明文（证明库里存的是可用的密文，而不是把字段丢掉）
            GitLabConfig freshGitlab = ctx.getBean(GitLabConfig.class);
            assertEquals("glpat-plain-restart-9999", freshGitlab.getToken());
            assertEquals("whsec-plain-restart-8888", freshGitlab.getWebhookSecret());
        }
    }

    // ---------- 2. 库里不许有明文（判据：token 字段） ----------

    @Test
    void sensitiveValuesAreEncryptedAtRest() {
        String token = "glpat-plain-9988";
        String webhook = "whsec-plain-7766";
        service.update(new CodegenConfigUpdateRequest(null, null, null, null,
                new CodegenConfigUpdateRequest.GitlabUpdate(true, false, "http://gitlab.real:8080",
                        token, webhook, null, null),
                null, null, null, null, null, null, null, null, null, null), 1L, "tester");

        CodegenConfig row = repository.findById(1).orElseThrow(() -> new AssertionError("应写入单行配置"));
        String json = row.getConfigJson();
        assertNotNull(json);
        assertFalse(json.contains(token),
                "config_json 里不允许出现明文 token（加密是硬要求，不是可选）：" + json);
        assertFalse(json.contains(webhook),
                "config_json 里不允许出现明文 webhookSecret：" + json);
        assertTrue(json.contains("\"tokenEnc\":\"v1:"),
                "token 应以 v1: 密文形式落库：" + json);
        assertTrue(json.contains("\"webhookSecretEnc\":\"v1:"),
                "webhookSecret 应以 v1: 密文形式落库：" + json);
        assertNotNull(row.getUpdatedAt(), "落库应记录保存时间");
        assertEquals(1L, row.getUpdatedBy(), "落库应记录操作人");
    }

    // ---------- 3. JSON 坏了：不炸启动，回落 yml，并如实告诉界面 ----------

    @Test
    void corruptedJsonFallsBackToYmlWithoutFailingStartup() {
        saveRow("{ this is definitely not json }");

        try (AnnotationConfigApplicationContext ctx = startFreshContext()) {
            CodeGenConfigService restarted = ctx.getBean(CodeGenConfigService.class);
            CodegenConfigVO cfg = restarted.get();

            assertFalse(cfg.configLoadedFromDb(),
                    "读不出来必须置 false——静默回落正是这次事故的成因（界面看起来很像是配好了）");
            assertEquals(Boolean.TRUE, cfg.gitlab().mock(), "回落 application.yml 默认（mock=true）");
            assertEquals("", cfg.gitlab().endpoint(), "回落 application.yml 默认（endpoint 空）");
        }
    }

    // ---------- 4. JSON 缺字段：缺的用默认，不 NPE ----------

    @Test
    void missingFieldsFallBackToDefaults() {
        saveRow("{\"maxConcurrency\":9,\"gitlab\":{\"endpoint\":\"http://only-endpoint\"}}");

        try (AnnotationConfigApplicationContext ctx = startFreshContext()) {
            CodeGenConfigService restarted = ctx.getBean(CodeGenConfigService.class);
            CodegenConfigVO cfg = restarted.get();

            assertEquals(9, cfg.maxConcurrency(), "有的字段照用");
            assertEquals("http://only-endpoint", cfg.gitlab().endpoint(), "嵌套对象里的字段照用");
            assertEquals(Boolean.TRUE, cfg.gitlab().mock(), "缺的字段回落默认（JSON 列无法约束，必须容错）");
            assertEquals(3, cfg.retryDefault(), "缺的标量字段回落 yml 默认");
            assertEquals(Boolean.TRUE, cfg.configLoadedFromDb());
        }
    }

    // ---------- 5. 恢复默认：删行 + 内存立即回落 ----------

    @Test
    void resetDeletesRowAndRestoresYmlDefaults() {
        service.update(new CodegenConfigUpdateRequest(7, null, null, null,
                new CodegenConfigUpdateRequest.GitlabUpdate(true, false, "http://gitlab.real:8080",
                        "glpat-plain-reset-1111", null, null, null),
                null, null, null, null, null, null, null, null, null, null));
        assertTrue(repository.findById(1).isPresent());

        service.resetPersisted(1L, "tester");

        assertTrue(repository.findById(1).isEmpty(), "「恢复默认」应删掉落库那一行");
        assertEquals(4, service.get().maxConcurrency(), "内存立即回到 yml 默认（不需要重启）");
        assertEquals(Boolean.TRUE, service.get().gitlab().mock(), "mock 开关回到 yml 默认");
        assertEquals("", service.get().gitlab().tokenMasked(), "token 回到 yml 默认（未配置）");
        assertFalse(service.get().configLoadedFromDb(), "恢复默认后不再是「库里的配置」");
    }

    // ---------- 6. lock-store 不落库（启动期锁定项） ----------

    @Test
    void lockStoreIsNotPersisted() {
        service.update(new CodegenConfigUpdateRequest(null, null, null, "redis", null,
                null, null, null, null, null, null, null, null, null, null));

        String json = repository.findById(1).orElseThrow().getConfigJson();
        assertFalse(json.contains("redis"), "lock-store 是启动期锁定项，不该被界面写进库：" + json);
        assertFalse(json.contains("lockStore"), "JSON 里不应出现 lockStore 字段：" + json);
    }

    private void saveRow(String json) {
        CodegenConfig row = new CodegenConfig();
        row.setId(1);
        row.setConfigJson(json);
        row.setUpdatedAt(Instant.now());
        row.setUpdatedBy(1L);
        repository.save(row);
    }
}
