package com.bank.aird.ai;

import com.bank.aird.ai.model.StoryDraft;
import com.bank.aird.dto.ai.AiRuntimeStatusVO;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.service.ModelConfigService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * AI 运行时状态与连通性测试服务（供 {@code /ai/runtime-status} 与 {@code /model-configs/{id}/test}）。
 *
 * <p><b>为什么需要它</b>：前端不得自行判断模式，只看后端下发的 {@code mode}；同时"混合态"要能逐阶段
 * 标注（哪些阶段真的走真实模型），否则用户会以为整条链路都是真实 AI。</p>
 */
@Service
public class AiRuntimeStatusService {

    private final AiModeService aiModeService;
    private final ModelConfigService modelConfigService;
    private final AiClient aiClient;

    public AiRuntimeStatusService(AiModeService aiModeService,
                                  ModelConfigService modelConfigService,
                                  AiClient aiClient) {
        this.aiModeService = aiModeService;
        this.modelConfigService = modelConfigService;
        this.aiClient = aiClient;
    }

    /** 运行时状态（只读）。 */
    public AiRuntimeStatusVO status() {
        AiModeService.Decision d = aiModeService.decide();
        ModelConfig cfg = d.config();
        boolean realMode = d.mode() == AiMode.REAL;

        boolean keyFromDb = cfg != null && cfg.getApiKeyEnc() != null && !cfg.getApiKeyEnc().isBlank();
        boolean keyFromEnv = !keyFromDb && aiModeService.apiKeyFromEnv() != null;
        String keySource = keyFromDb ? "DB" : (keyFromEnv ? "ENV" : "NONE");

        List<AiRuntimeStatusVO.StageSkillVO> stages = new ArrayList<>();
        for (SkillStageEnum s : SkillStageEnum.values()) {
            // applied = 该阶段此刻是否真的会走真实模型。
            // 与 AiGatewayRouter 共用 AiStagePolicy 同一份名单——「徽标说的」即「路由做的」。
            boolean applied = AiStagePolicy.usesReal(d.mode(), s, aiModeService.isForceMock());
            stages.add(new AiRuntimeStatusVO.StageSkillVO(
                    s.getOrder(), s.name(), s.getLabel(), null, null, true, applied));
        }

        return new AiRuntimeStatusVO(
                d.mode().name(), d.reason(), aiModeService.isForceMock(),
                cfg == null ? null : cfg.getId(),
                cfg == null ? null : cfg.getName(),
                cfg == null ? null : cfg.getBaseUrl(),
                cfg == null ? null : cfg.getModel(),
                keyFromDb || keyFromEnv, keySource,
                d.degradedConfig(), stages);
    }

    /**
     * 连通性测试（发一次最小请求）。结果不落库。
     *
     * <p>失败时返回 {@code ok=false} + 分类好的中文文案，<b>不抛异常</b>——测试按钮要能显示失败原因。</p>
     */
    public com.bank.aird.dto.ai.ModelConfigTestVO test(Long id) {
        ModelConfig cfg = modelConfigService.getOrThrow(id);
        long start = System.currentTimeMillis();
        String apiKey = null;
        try {
            apiKey = (cfg.getApiKeyEnc() != null && !cfg.getApiKeyEnc().isBlank())
                    ? modelConfigService.decryptApiKey(cfg.getApiKeyEnc())
                    : aiModeService.apiKeyFromEnv();
            AiResponse resp = aiClient.ping(cfg.getBaseUrl(), apiKey,
                    cfg.getTimeout() == null ? 60 : cfg.getTimeout(), cfg.getModel());
            // 探测只验证鉴权与连通，正文不是必要条件（推理模型可能把预算全烧在思维链上）。
            // 但「没产出正文」这件事得让人看见，否则用户下次在真实调用里遇到空产物会更困惑。
            boolean truncated = "length".equalsIgnoreCase(resp.finishReason());
            String message = truncated || resp.content() == null || resp.content().isBlank()
                    ? "连通正常；本次探测达到 token 上限，仅验证了鉴权与连通性"
                    : "连通正常";
            return new com.bank.aird.dto.ai.ModelConfigTestVO(true,
                    System.currentTimeMillis() - start, resp.upstreamModel(), null,
                    message);
        } catch (AiUnavailableException e) {
            return new com.bank.aird.dto.ai.ModelConfigTestVO(false,
                    System.currentTimeMillis() - start, cfg.getModel(),
                    e.getErrorCode().name(), AiErrorSanitizer.sanitize(e.getMessage()));
        } catch (AiOutputInvalidException e) {
            return new com.bank.aird.dto.ai.ModelConfigTestVO(false,
                    System.currentTimeMillis() - start, cfg.getModel(),
                    AiErrorCode.AI_OUTPUT_INVALID.name(), AiErrorSanitizer.sanitize(e.getMessage()));
        } catch (RuntimeException e) {
            return new com.bank.aird.dto.ai.ModelConfigTestVO(false,
                    System.currentTimeMillis() - start, cfg.getModel(),
                    AiErrorCode.AI_UNKNOWN.name(),
                    AiErrorSanitizer.sanitize("调用异常：" + e.getClass().getSimpleName()));
        } finally {
            apiKey = null;   // 用完即弃
        }
    }
}
