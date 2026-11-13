package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.system.ModelConfigVO;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.repository.ModelConfigRepository;
import com.bank.aird.service.identity.CredentialCryptoService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

/**
 * AI 模型配置服务（OpenAI 兼容接口 base_url/api_key/model）。
 *
 * <p><b>v1.2 P0 修复（密钥边界）</b>：</p>
 * <ol>
 *   <li><b>对外只返回 {@link ModelConfigVO}</b>——含「是否已配置」与尾 4 位掩码，<b>永不返回 {@code apiKeyEnc}</b>；
 *       实体不再离开本服务，避免后续调用方再次把密文吐给前端。</li>
 *   <li><b>密钥改用仓库既有的 AES-256-GCM 能力</b>（{@link CredentialCryptoService}，密文格式
 *       {@code v1:Base64(iv||cipher)}），替换 v1.1 的裸 Base64（可逆、等于明文）。</li>
 *   <li><b>空 key = 不修改</b>：编辑页留空/传空白时不覆盖已存密钥（新增配置未填 key 则保持未配置）。</li>
 *   <li><b>存量兼容</b>：v1.1 及更早落库的裸 Base64 行仍可解密（{@link #decryptApiKey(String)} 只读兼容），
 *       下次保存该行时自动升级为 GCM 密文。</li>
 * </ol>
 *
 * <p><b>日志约束</b>：本类任何分支都不得打印 key 的明文或密文（含异常信息）。</p>
 */
@Service
public class ModelConfigService {

    /** GCM 密文前缀（{@link CredentialCryptoService#encrypt(String)} 的输出格式）。 */
    private static final String GCM_PREFIX = "v1:";

    private final ModelConfigRepository modelConfigRepository;
    private final IdGenerator idGenerator;
    private final CredentialCryptoService credentialCryptoService;

    public ModelConfigService(ModelConfigRepository modelConfigRepository, IdGenerator idGenerator,
                              CredentialCryptoService credentialCryptoService) {
        this.modelConfigRepository = modelConfigRepository;
        this.idGenerator = idGenerator;
        this.credentialCryptoService = credentialCryptoService;
    }

    /** 列表（脱敏视图；密文不出本服务）。 */
    public List<ModelConfigVO> list() {
        return modelConfigRepository.findAll().stream().map(this::toVo).toList();
    }

    /**
     * 新增/编辑配置。
     *
     * @param apiKey 明文密钥；<b>null 或空白 = 不修改</b>（不覆盖已存密钥）
     * @return 脱敏视图
     */
    @Transactional
    public ModelConfigVO save(Long id, String name, String baseUrl, String apiKey,
                              String model, boolean defaultFlag, boolean active) {
        ModelConfig cfg = id == null ? new ModelConfig() : getOrThrow(id);
        if (id == null) {
            cfg.setId(idGenerator.nextId());
        }
        cfg.setName(name);
        cfg.setBaseUrl(baseUrl);
        if (apiKey != null && !apiKey.isBlank()) {
            // AES-256-GCM（随机 IV）；不再使用裸 Base64
            cfg.setApiKeyEnc(credentialCryptoService.encrypt(apiKey.trim()));
        }
        cfg.setModel(model);
        cfg.setActive(active);
        if (defaultFlag) {
            clearOtherDefaults(cfg.getId());
        }
        cfg.setDefaultFlag(defaultFlag);
        return toVo(modelConfigRepository.save(cfg));
    }

    /**
     * 把<b>其它</b>默认配置全部取消（全局最多一条 {@code default_flag=true}）。
     *
     * <p><b>为什么不用 {@code findByDefaultFlagTrue()}（v1.2 修复）</b>：该方法返回 {@code Optional}，
     * 库里一旦有两条 {@code default_flag=true}（脏数据、并发保存、或手工改库），Spring Data 会抛
     * {@code IncorrectResultSizeDataAccessException} —— 管理员一点「设为默认」就 500。</p>
     *
     * <p><b>为什么必须"全部"而不是"第一条"</b>：旧实现只处理一条，剩下那条仍然是默认，
     * 结果库里长期存在多条默认，模式裁决只能挑一条，行为不可预期。</p>
     *
     * @param keepId 本次要设为默认的配置 ID（可空 = 新增场景，此时全部取消）
     */
    private void clearOtherDefaults(Long keepId) {
        List<ModelConfig> defaults = modelConfigRepository.findAllByDefaultFlagTrueOrderByIdDesc();
        List<ModelConfig> stale = defaults.stream()
                .filter(old -> keepId == null || !keepId.equals(old.getId()))
                .filter(old -> Boolean.TRUE.equals(old.getDefaultFlag()))
                .toList();
        for (ModelConfig old : stale) {
            old.setDefaultFlag(false);
        }
        if (!stale.isEmpty()) {
            modelConfigRepository.saveAll(stale);
        }
    }

    @Transactional
    public void delete(Long id) {
        modelConfigRepository.delete(getOrThrow(id));
    }

    public ModelConfig getOrThrow(Long id) {
        return modelConfigRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("模型配置不存在: " + id));
    }

    /** 实体 → 脱敏视图（掩码失败一律退化为 {@code ****}，绝不回显密文）。 */
    public ModelConfigVO toVo(ModelConfig cfg) {
        boolean configured = cfg.getApiKeyEnc() != null && !cfg.getApiKeyEnc().isBlank();
        return new ModelConfigVO(
                cfg.getId(), cfg.getName(), cfg.getBaseUrl(), cfg.getModel(),
                cfg.getTemperature(), cfg.getSupportsJsonSchema(), cfg.getTimeout(), cfg.getMaxRetries(),
                cfg.getDefaultFlag(), cfg.getActive(),
                configured,
                configured ? maskedTail(cfg.getApiKeyEnc()) : null);
    }

    /**
     * 解密密钥，供 AI 网关调用时使用（<b>调用方用后即弃，禁止落日志/落库/回显</b>）。
     *
     * <p>兼容两种格式：{@code v1:} 前缀的 GCM 密文；v1.1 及更早的裸 Base64 存量行。</p>
     */
    public String decryptApiKey(String apiKeyEnc) {
        if (apiKeyEnc == null || apiKeyEnc.isBlank()) {
            throw new BusinessException(400, "该模型配置未设置 API Key");
        }
        String stored = apiKeyEnc.trim();
        if (stored.startsWith(GCM_PREFIX)) {
            return credentialCryptoService.decrypt(stored);
        }
        // 存量兼容：v1.1 的裸 Base64（只读；下次保存即升级为 GCM）
        try {
            byte[] raw = Base64.getDecoder().decode(stored);
            for (byte b : raw) {
                int v = b & 0xff;
                if (v < 0x20 || v > 0x7e) {
                    throw new IllegalArgumentException("非可打印 ASCII");
                }
            }
            return new String(raw, StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            throw new BusinessException(500, "模型配置的 API Key 无法解密（密文格式不支持，请重新保存该配置）");
        }
    }

    /** 尾 4 位掩码：{@code ****ab12}；密钥过短或无法解密时返回 {@code ****}。 */
    private String maskedTail(String apiKeyEnc) {
        try {
            String plain = decryptApiKey(apiKeyEnc);
            if (plain.length() <= 4) {
                return "****";
            }
            return "****" + plain.substring(plain.length() - 4);
        } catch (RuntimeException e) {
            // 不打印任何异常细节（可能含密文），统一退化为全掩码
            return "****";
        }
    }
}
