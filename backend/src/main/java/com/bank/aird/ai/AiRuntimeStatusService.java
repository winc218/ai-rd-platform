package com.bank.aird.ai;

import com.bank.aird.ai.model.StoryDraft;
import com.bank.aird.dto.ai.AiRuntimeStatusVO;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.service.ModelConfigService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * AI 运行时状态与连通性测试服务（供 {@code /ai/runtime-status} 与 {@code /model-configs/{id}/test}）。
 *
 * <p><b>为什么需要它</b>：前端不得自行判断模式，只看后端下发的 {@code mode}；同时"混合态"要能逐阶段
 * 标注（哪些阶段真的走真实模型），否则用户会以为整条链路都是真实 AI。</p>
 */
@Service
public class AiRuntimeStatusService {

    /**
     * 本轮<b>真正</b>走真实模型的阶段。
     *
     * <p><b>此处必须与代码里实际的 aiGateway 调用点一一对应</b>，宁可少写也不能多写：
     * 多写一个阶段，徽标就会对用户谎称该阶段是真实 AI（v1.2 终验发现的实际问题：
     * 曾声明 ①②③④⑪ 五个阶段，但实际只有 ②⑪ 的生成入口走门面，①③④ 仍直连 Mock）。</p>
     *
     * <p>新增阶段接入真实模型时，先确认该阶段<b>生成入口</b>（不是解析容错判断）已改为调用
     * {@code aiGateway}，再把枚举加进来。</p>
     */
    /**
     * 本轮真实执行的阶段（<b>必须与实际的 {@code aiGateway.*} 调用点一一对应</b>）。
     *
     * <p>宁可少写也不能多写：多写一个就是徽标说谎，用户会以为某阶段走了真实模型，
     * 实际是 Mock 产物——这正是 v1.2 验收里判"不通过"的造假风险。</p>
     *
     * <p>当前已接通：</p>
     * <ul>
     *   <li>① 需求评审 — {@code ReviewService.runAiReview} → {@code aiGateway.review}</li>
     *   <li>② 需规生成 — {@code SpecDocService.generate} → {@code aiGateway.specMarkdown}</li>
     *   <li>④ 特性故事 — {@code FeatureVersionService.regenerate} → {@code aiGateway.featureStories}</li>
     *   <li>⑤ 代码生成 — {@code PlatformGenCoordinator.generateArtifacts} → {@code aiGateway.fileResults}</li>
     *   <li>⑪ 测试报告 — {@code PipelineService.generateTestReport} → {@code aiGateway.testReport}</li>
     * </ul>
     *
     * <p><b>未接通（保持 Mock，因此不写进来）</b>：⑥⑦（{@code AutoLoopOrchestrator} 已走门面，
     * 但它们的产物只写 {@code artifact_result}、没有落仓库的路径，本轮保持 Mock）。
     * ⑤ 代码生成已接通：{@code PlatformGenCoordinator.generateArtifacts} 会真实调
     * {@code aiGateway.fileResults}，产物经审核后提交进仓库。</p>
     *
     * <p><b>③ 的口径说明</b>：③ 的入口是独立的 {@code POST /requirements/{id}/spec/pre-review}
     * （只读、不推状态机），不是流程自动触发。但它<b>确实具备真实能力且已实测真跑</b>
     * （{@code spec_review@1.0.0 | deepseek-flash | REAL}）。本字段标的是"该阶段是否接入了
     * 真实模型能力"，不是"每次流程都会自动调"，故计入。</p>
     */
    private static final Set<SkillStageEnum> REAL_STAGES = AiStagePolicy.REAL_STAGES;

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
            return new com.bank.aird.dto.ai.ModelConfigTestVO(true,
                    System.currentTimeMillis() - start, resp.upstreamModel(), null,
                    "连通正常");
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
