package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.system.ModelConfigVO;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.repository.ModelConfigRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * v1.2 P0 回归：模型配置的密钥边界。
 *
 * <p>对应缺陷：{@code GET /api/v1/model-configs} 直接返回实体，{@code apiKeyEnc}（当时为裸 Base64，
 * 可逆 = 明文）原样回给前端。本测试守住四条：</p>
 * <ol>
 *   <li>列表响应序列化后<b>不含</b> key 明文、也不含 {@code apiKeyEnc} 字段；</li>
 *   <li>掩码为尾 4 位（{@code ****ab12}）；</li>
 *   <li>空 key 保存<b>不覆盖</b>已存密钥；</li>
 *   <li>密钥落库为 AES-GCM 密文（{@code v1:} 前缀），v1.1 裸 Base64 存量行仍可解密（升级前不炸）。</li>
 * </ol>
 */
@SpringBootTest
@Transactional
class ModelConfigKeyBoundaryTest {

    private static final String API_KEY = "sk-v12-DEEPSEEK-SECRET-9f3a7b12";

    @Autowired
    private ModelConfigService modelConfigService;
    @Autowired
    private ModelConfigRepository modelConfigRepository;
    @Autowired
    private com.bank.aird.common.IdGenerator idGenerator;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 造一条配置（默认标识置 false，避免动到种子里的默认配置）。 */
    private ModelConfigVO newConfig(String apiKey) {
        return modelConfigService.save(null, "DeepSeek 真实接入", "https://api.deepseek.com/v1",
                apiKey, "deepseek-v4.1-flash", false, true);
    }

    @Test
    void listResponseNeverContainsKey() throws Exception {
        ModelConfigVO saved = newConfig(API_KEY);
        assertTrue(saved.apiKeyConfigured(), "已配置密钥");
        assertEquals("****" + API_KEY.substring(API_KEY.length() - 4), saved.apiKeyMasked());

        List<ModelConfigVO> list = modelConfigService.list();
        ModelConfigVO row = list.stream().filter(v -> v.id().equals(saved.id())).findFirst().orElseThrow();
        assertEquals("****7b12", row.apiKeyMasked(), "掩码 = **** + 尾 4 位");

        // 整个列表序列化成 JSON（即真实 HTTP 响应体）：不得出现明文、不得出现密文字段
        String json = objectMapper.writeValueAsString(list);
        assertFalse(json.contains(API_KEY), "响应体不得含 key 明文");
        assertFalse(json.contains("apiKeyEnc"), "响应体不得含密文字段 apiKeyEnc");
        assertFalse(json.contains(Base64.getEncoder().encodeToString(API_KEY.getBytes(StandardCharsets.UTF_8))),
                "响应体不得含 key 的 Base64");
        assertTrue(json.contains("apiKeyMasked"), "只暴露掩码字段");
        assertTrue(json.contains("apiKeyConfigured"), "只暴露是否已配置");
    }

    @Test
    void keyStoredAsAesGcmCiphertext() {
        ModelConfigVO saved = newConfig(API_KEY);
        ModelConfig row = modelConfigRepository.findById(saved.id()).orElseThrow();

        assertNotEquals(API_KEY, row.getApiKeyEnc(), "库中不得为明文");
        assertFalse(row.getApiKeyEnc().contains(API_KEY), "密文不得含明文片段");
        assertTrue(row.getApiKeyEnc().startsWith("v1:"), "必须为 AES-GCM 密文（v1: 前缀），不再是裸 Base64");
        assertNotEquals(Base64.getEncoder().encodeToString(API_KEY.getBytes(StandardCharsets.UTF_8)),
                row.getApiKeyEnc(), "不得沿用可逆 Base64");
        // 内部可正确解密（AI 网关调用用）
        assertEquals(API_KEY, modelConfigService.decryptApiKey(row.getApiKeyEnc()));
    }

    @Test
    void blankKeyOnSaveDoesNotOverwriteExisting() {
        ModelConfigVO created = newConfig(API_KEY);

        // 编辑态：前端留空 → 不修改
        modelConfigService.save(created.id(), "DeepSeek 真实接入", "https://api.deepseek.com/v1",
                "", "deepseek-v4.1-flash", false, true);
        ModelConfig afterBlank = modelConfigRepository.findById(created.id()).orElseThrow();
        assertEquals(API_KEY, modelConfigService.decryptApiKey(afterBlank.getApiKeyEnc()), "空串不得覆盖");

        // 传 null 同样不修改
        modelConfigService.save(created.id(), "DeepSeek 真实接入", "https://api.deepseek.com/v1",
                null, "deepseek-v4.1-flash", false, true);
        assertEquals(API_KEY, modelConfigService.decryptApiKey(
                modelConfigRepository.findById(created.id()).orElseThrow().getApiKeyEnc()), "null 不得覆盖");

        // 纯空白字符串同样不修改
        modelConfigService.save(created.id(), "DeepSeek 真实接入", "https://api.deepseek.com/v1",
                "   ", "deepseek-v4.1-flash", false, true);
        assertEquals(API_KEY, modelConfigService.decryptApiKey(
                modelConfigRepository.findById(created.id()).orElseThrow().getApiKeyEnc()), "空白不得覆盖");
    }

    @Test
    void newConfigWithoutKeyIsNotConfigured() {
        ModelConfigVO vo = modelConfigService.save(null, "未配密钥", "https://api.deepseek.com/v1",
                null, "deepseek-v4.1-flash", false, true);
        assertFalse(vo.apiKeyConfigured(), "未填 key 即未配置");
        assertNull(vo.apiKeyMasked(), "未配置时无掩码");
    }

    @Test
    void legacyBase64RowStillDecrypts() {
        // v1.1 及更早落库的裸 Base64 存量行：本次修复后仍可读（下次保存自动升级为 GCM）
        String legacy = Base64.getEncoder().encodeToString(API_KEY.getBytes(StandardCharsets.UTF_8));
        assertEquals(API_KEY, modelConfigService.decryptApiKey(legacy), "存量裸 Base64 兼容");
    }

    @Test
    void missingKeyDecryptIsRejected() {
        assertThrows(BusinessException.class, () -> modelConfigService.decryptApiKey(null));
        assertThrows(BusinessException.class, () -> modelConfigService.decryptApiKey("  "));
    }

    @Test
    void maskedNeverFallsBackToCiphertext() {
        ModelConfigVO vo = newConfig(API_KEY);
        ModelConfig row = modelConfigRepository.findById(vo.id()).orElseThrow();
        assertNotNull(vo.apiKeyMasked());
        assertFalse(vo.apiKeyMasked().contains(row.getApiKeyEnc()), "掩码不得回显密文");
        assertTrue(vo.apiKeyMasked().startsWith("****"));
    }

    // ---------- 默认配置唯一性（v1.2：多值查询，禁止 Optional 单值） ----------

    /** 直接落一条 {@code default_flag=true} 的配置（模拟脏数据/并发产生的多默认）。 */
    private ModelConfig insertDefault(String name) {
        ModelConfig cfg = new ModelConfig();
        cfg.setId(idGenerator.nextId());
        cfg.setName(name);
        cfg.setBaseUrl("https://api.deepseek.com/v1");
        cfg.setModel("deepseek-v4.1-flash");
        cfg.setTemperature(new java.math.BigDecimal("0.30"));
        cfg.setSupportsJsonSchema(true);
        cfg.setTimeout(60);
        cfg.setMaxRetries(2);
        cfg.setDefaultFlag(true);
        cfg.setActive(true);
        return modelConfigRepository.save(cfg);
    }

    private long countDefaults() {
        return modelConfigRepository.findAllByDefaultFlagTrueOrderByIdDesc().size();
    }

    @Test
    void savingNewDefaultClearsAllExistingDefaultsWithoutThrowing() {
        // 预置两条脏数据（正是 v1.1 那段 findByDefaultFlagTrue() 会 500 的场景）
        ModelConfig staleA = insertDefault("旧默认 A");
        ModelConfig staleB = insertDefault("旧默认 B");
        assertTrue(countDefaults() >= 2, "前置：库里至少两条默认");

        // 保存一条新的默认：旧实现会在这里抛 IncorrectResultSizeDataAccessException
        ModelConfigVO saved = modelConfigService.save(null, "新默认", "https://api.deepseek.com",
                null, "deepseek-v4.1-flash", true, true);

        assertEquals(1, countDefaults(), "全局最多一条 default_flag=true");
        assertEquals(saved.id(),
                modelConfigRepository.findAllByDefaultFlagTrueOrderByIdDesc().get(0).getId(),
                "唯一默认必须是刚保存的这条");
        assertFalse(modelConfigRepository.findById(staleA.getId()).orElseThrow().getDefaultFlag(),
                "旧默认 A 必须被取消");
        assertFalse(modelConfigRepository.findById(staleB.getId()).orElseThrow().getDefaultFlag(),
                "旧默认 B 必须被取消（旧实现在此会漏掉一条）");
    }

    @Test
    void editingSameDefaultKeepsItselfDefault() {
        ModelConfig only = insertDefault("唯一默认");
        // 编辑同一条并保持 defaultFlag=true：不能把它自己取消掉
        modelConfigService.save(only.getId(), "唯一默认（改名）", "https://api.deepseek.com",
                null, "deepseek-v4.1-flash", true, true);

        List<ModelConfig> defaults = modelConfigRepository.findAllByDefaultFlagTrueOrderByIdDesc();
        assertEquals(1, defaults.size());
        assertEquals(only.getId(), defaults.get(0).getId(), "编辑自身默认不能把自己取消");
    }

    @Test
    void savingNonDefaultLeavesExistingDefaultUntouched() {
        ModelConfig existing = insertDefault("现有默认");
        ModelConfigVO other = modelConfigService.save(null, "非默认配置", "https://api.deepseek.com",
                null, "deepseek-v4.1-flash", false, true);

        assertFalse(other.defaultFlag());
        assertTrue(modelConfigRepository.findById(existing.getId()).orElseThrow().getDefaultFlag(),
                "保存非默认配置不得影响现有默认");
    }
}
