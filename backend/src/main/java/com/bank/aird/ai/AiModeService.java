package com.bank.aird.ai;

import com.bank.aird.entity.ModelConfig;
import com.bank.aird.repository.ModelConfigRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/**
 * AI 模式裁决（<b>唯一真源</b>；前端只读后端下发的 {@code aiMode}，不得自行推断）。
 *
 * <p><b>判定规则</b>（方案 §6.1，逐条对应）：</p>
 * <ol>
 *   <li>{@code app.ai.default-mock=true} → <b>强制 MOCK</b>（该键语义澄清为「强制 Mock 开关」）；</li>
 *   <li>无默认配置 / 默认配置未启用 → MOCK；</li>
 *   <li>baseUrl 空或 {@code mock://} 开头 → MOCK；</li>
 *   <li>model 空 → MOCK；</li>
 *   <li>否则 <b>REAL</b> —— <b>这里刻意不校验 key</b>：配了真实但没 key 时判 REAL，
 *       调用时报 {@code AI_AUTH}。若判 MOCK，就成了"管理员以为接了真实、实际跑拟真"。</li>
 * </ol>
 *
 * <p><b>为什么不读 {@code app.ai.default-mock} 做 per-request 判断</b>：它是 {@code @Value}，
 * 改它必须重启；"运行时切换"用数据库里的 {@code active} 标志，这才是管理员可操作、可即时验证的开关。</p>
 *
 * <p><b>脏数据处理</b>：不走 {@code ModelConfigRepository.findByDefaultFlagTrue()}（返回
 * {@code Optional}，库里有两条 {@code default_flag=true} 时直接抛
 * {@code IncorrectResultSizeDataAccessException}，配置页 500）；改用多值查询取 id 最大的一条，
 * 并置 {@code degradedConfig}。</p>
 */
@Service
public class AiModeService {

    private static final Logger log = LoggerFactory.getLogger(AiModeService.class);

    private final ModelConfigRepository modelConfigRepository;

    /** 强制 Mock 开关（保留原键名 {@code app.ai.default-mock}，语义为「强制 Mock」）。 */
    @Value("${app.ai.default-mock:true}")
    private boolean forceMock;

    /** 无 key 时的环境变量兜底（方案 §11）。 */
    @Value("${app.ai.api-key-env:AI_API_KEY}")
    private String apiKeyEnv = "AI_API_KEY";

    public AiModeService(ModelConfigRepository modelConfigRepository) {
        this.modelConfigRepository = modelConfigRepository;
    }

    /** 当前生效模式。 */
    public AiMode current() {
        return decide().mode();
    }

    /** 判定结果（含原因与命中的配置，供 {@code /ai/runtime-status} 与排障用）。 */
    public Decision decide() {
        if (forceMock) {
            return new Decision(AiMode.MOCK, "FORCE_MOCK", null, false);
        }
        List<ModelConfig> defaults = modelConfigRepository.findAllByDefaultFlagTrueOrderByIdDesc();
        boolean degraded = defaults.size() > 1;
        if (degraded) {
            log.warn("检测到 {} 条默认模型配置（default_flag=true），取 id 最大的一条；请清理脏数据",
                    defaults.size());
        }
        ModelConfig cfg = degraded ? defaults.get(0) : (defaults.isEmpty() ? null : defaults.get(0));
        if (cfg == null) {
            return new Decision(AiMode.MOCK, "NO_DEFAULT_CONFIG", null, degraded);
        }
        if (!Boolean.TRUE.equals(cfg.getActive())) {
            return new Decision(AiMode.MOCK, "CONFIG_INACTIVE", cfg, degraded);
        }
        String baseUrl = cfg.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank() || baseUrl.trim().startsWith("mock://")) {
            return new Decision(AiMode.MOCK, "MOCK_BASE_URL", cfg, degraded);
        }
        if (cfg.getModel() == null || cfg.getModel().isBlank()) {
            return new Decision(AiMode.MOCK, "NO_MODEL", cfg, degraded);
        }
        // 刻意不校验 key：配了真实但没 key → REAL，调用时报 AI_AUTH，绝不静默降级
        return new Decision(AiMode.REAL, "DEFAULT_CONFIG_ACTIVE", cfg, degraded);
    }

    /** 兜底读取环境变量里的 key（{@code api_key_enc} 为空时才用）；无则返回 null。 */
    public String apiKeyFromEnv() {
        String name = apiKeyEnv == null || apiKeyEnv.isBlank() ? "AI_API_KEY" : apiKeyEnv.trim();
        String v = System.getenv(name);
        return v == null || v.isBlank() ? null : v.trim();
    }

    /** 当前强制 Mock 开关值。 */
    public boolean isForceMock() {
        return forceMock;
    }

    /** 判定结果。 */
    public record Decision(AiMode mode, String reason, ModelConfig config, boolean degradedConfig) {
        public boolean hasConfig() {
            return Objects.nonNull(config);
        }
    }
}
