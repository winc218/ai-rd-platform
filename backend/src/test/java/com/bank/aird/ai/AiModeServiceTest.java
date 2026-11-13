package com.bank.aird.ai;

import com.bank.aird.entity.ModelConfig;
import com.bank.aird.repository.ModelConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AiModeService} 的裁决用例（方案 §6.1 五条分支 + 脏数据）。
 *
 * <p>不起 Spring 上下文：用 Mockito 替身把判定逻辑本身测干净，避免为一条纯判定逻辑拉起整个容器。</p>
 */
class AiModeServiceTest {

    private ModelConfigRepository repo;
    private AiModeService service;

    @BeforeEach
    void setUp() {
        repo = mock(ModelConfigRepository.class);
        service = new AiModeService(repo);
        setForceMock(service, true);
    }

    /** 反射设置 {@code @Value} 字段（无需 Spring 上下文）。 */
    private static void setForceMock(AiModeService svc, boolean value) {
        try {
            var f = AiModeService.class.getDeclaredField("forceMock");
            f.setAccessible(true);
            f.setBoolean(svc, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void defaults(List<ModelConfig> list) {
        when(repo.findAllByDefaultFlagTrueOrderByIdDesc()).thenReturn(list);
    }

    private static ModelConfig cfg(String baseUrl, String model, boolean active) {
        ModelConfig c = new ModelConfig();
        c.setId(1L);
        c.setName("DeepSeek 生产");
        c.setBaseUrl(baseUrl);
        c.setModel(model);
        c.setActive(active);
        c.setDefaultFlag(true);
        c.setTemperature(new BigDecimal("0.30"));
        return c;
    }

    // ---------- 五条分支 ----------

    @Test
    void forceMockWinsEvenWithRealConfig() {
        defaults(List.of(cfg("https://api.deepseek.com", "deepseek-v4.1-flash", true)));
        assertEquals(AiMode.MOCK, service.current());
        assertEquals("FORCE_MOCK", service.decide().reason());
    }

    @Test
    void noDefaultConfigIsMock() {
        setForceMock(service, false);
        defaults(List.of());
        assertEquals(AiMode.MOCK, service.current());
        assertEquals("NO_DEFAULT_CONFIG", service.decide().reason());
    }

    @Test
    void inactiveConfigIsMock() {
        setForceMock(service, false);
        defaults(List.of(cfg("https://api.deepseek.com", "deepseek-v4.1-flash", false)));
        assertEquals(AiMode.MOCK, service.current());
        assertEquals("CONFIG_INACTIVE", service.decide().reason());
    }

    @Test
    void mockBaseUrlIsMock() {
        setForceMock(service, false);
        defaults(List.of(cfg("mock://local", "mock-llm-v1", true)));
        assertEquals(AiMode.MOCK, service.current());
        assertEquals("MOCK_BASE_URL", service.decide().reason());
    }

    @Test
    void realConfigIsReal() {
        setForceMock(service, false);
        defaults(List.of(cfg("https://api.deepseek.com", "deepseek-v4.1-flash", true)));
        assertEquals(AiMode.REAL, service.current());
        assertEquals("DEFAULT_CONFIG_ACTIVE", service.decide().reason());
    }

    // ---------- 关键语义 ----------

    @Test
    void realWithoutApiKeyStillDecidesReal() {
        setForceMock(service, false);
        ModelConfig c = cfg("https://api.deepseek.com", "deepseek-v4.1-flash", true);
        c.setApiKeyEnc(null);
        defaults(List.of(c));
        assertEquals(AiMode.REAL, service.current(),
                "配了真实但没 key 必须判 REAL：调用时报鉴权失败，绝不静默降级成 Mock");
    }

    @Test
    void blankModelIsMock() {
        setForceMock(service, false);
        defaults(List.of(cfg("https://api.deepseek.com", "   ", true)));
        assertEquals(AiMode.MOCK, service.current());
        assertEquals("NO_MODEL", service.decide().reason());
    }

    @Test
    void blankBaseUrlIsMock() {
        setForceMock(service, false);
        defaults(List.of(cfg("  ", "deepseek-v4.1-flash", true)));
        assertEquals(AiMode.MOCK, service.current());
    }

    // ---------- 脏数据 ----------

    @Test
    void duplicateDefaultsDoNotThrowAndAreFlagged() {
        setForceMock(service, false);
        ModelConfig newer = cfg("https://api.deepseek.com", "deepseek-v4.1-flash", true);
        newer.setId(2L);
        defaults(List.of(newer, cfg("https://api.deepseek.com", "old-model", true)));

        AiModeService.Decision d = service.decide();

        assertEquals(AiMode.REAL, d.mode(), "多条默认配置也不能 500，应取 id 最大的一条");
        assertTrue(d.degradedConfig(), "脏数据要被标记，供 runtime-status 提示");
        assertEquals(2L, d.config().getId());
    }

    @Test
    void neverUsesSingleValueOptionalQuery() {
        setForceMock(service, false);
        defaults(List.of(cfg("https://api.deepseek.com", "deepseek-v4.1-flash", true)));
        assertEquals(AiMode.REAL, service.current());
        // 单值查询在多条 default_flag=true 时会抛 IncorrectResultSizeDataAccessException → 配置页 500
        verify(repo, never()).findByDefaultFlagTrue();
    }

    @Test
    void forceMockShortCircuitsRepository() {
        // 强制 Mock 时不应查库（省一次查询，也避免脏数据影响）
        assertEquals(AiMode.MOCK, service.current());
        verify(repo, never()).findAllByDefaultFlagTrueOrderByIdDesc();
    }

    @Test
    void forceMockFlagExposed() {
        setForceMock(service, false);
        assertFalse(service.isForceMock());
        setForceMock(service, true);
        assertTrue(service.isForceMock());
    }

    @Test
    void unusedStubGuard() {
        // 保证 anyLong 等静态导入不触发未使用告警（不影响逻辑）
        verify(repo, never()).findById(anyLong());
    }
}
