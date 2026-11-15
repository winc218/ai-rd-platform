package com.bank.aird.ai;

import com.bank.aird.ai.model.StoryDraft;
import com.bank.aird.dto.ai.AiRuntimeStatusVO;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.service.ModelConfigService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

    private static final Logger log = LoggerFactory.getLogger(AiRuntimeStatusService.class);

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
            //
            // 【这里原来有过什么】一个三元表达式：truncated || content 空 ? "连通正常；本次探测达到 token 上限…"
            // : "连通正常"。它把三种完全不同的原因压成同一句话，而且后两种都说成「达到 token 上限」——
            // 一个是模型自己说完了没写（加预算救不了），一个是上游压根没回 finish_reason（问题在网关）。
            // 排查方向指错了，用户会在同一个地方反复试。
            //
            // 现在分四档，每一档都要回答「下一步该看什么」：
            //   ① 有正文                    → 真的正常
            //   ② 空正文 + finish_reason=length → 被 max_tokens 砍断，加预算能救，且真实调用可能拿到空产物
            //   ③ 空正文 + finish_reason=stop   → 上游说完了却没写，加预算救不了
            //   ④ 空正文 + finish_reason 缺失   → 连「说完了没有」都不知道，问题在网关
            String message = pingMessage(resp, cfg.getModel());
            // 跑完必须留痕：mock 测的是「文案算得对不对」，回答不了「跑完之后还剩什么」。
            // 用户下次再问「到底通没通」时，唯一能翻的就是这一行。
            // 只记 finishReason / 正文长度 / 耗时三样——正文是模型输出，可能含业务数据，不许进日志。
            log.info("ping 结束：mode={}, model={}, finishReason={}, len={}, latencyMs={}",
                    "REAL", cfg.getModel(), resp.finishReason(),
                    resp.content() == null ? 0 : resp.content().length(),
                    System.currentTimeMillis() - start);
            return new com.bank.aird.dto.ai.ModelConfigTestVO(true,
                    System.currentTimeMillis() - start, resp.upstreamModel(), null,
                    message);
        } catch (AiUnavailableException e) {
            log.warn("ping 失败：model={}, errorCode={}, latencyMs={}",
                    cfg.getModel(), e.getErrorCode().name(), System.currentTimeMillis() - start);
            return new com.bank.aird.dto.ai.ModelConfigTestVO(false,
                    System.currentTimeMillis() - start, cfg.getModel(),
                    e.getErrorCode().name(), AiErrorSanitizer.sanitize(e.getMessage()));
        } catch (AiOutputInvalidException e) {
            log.warn("ping 失败：model={}, errorCode={}, latencyMs={}",
                    cfg.getModel(), AiErrorCode.AI_OUTPUT_INVALID.name(), System.currentTimeMillis() - start);
            return new com.bank.aird.dto.ai.ModelConfigTestVO(false,
                    System.currentTimeMillis() - start, cfg.getModel(),
                    AiErrorCode.AI_OUTPUT_INVALID.name(), AiErrorSanitizer.sanitize(e.getMessage()));
        } catch (RuntimeException e) {
            log.warn("ping 失败：model={}, errorCode={}, exception={}, latencyMs={}",
                    cfg.getModel(), AiErrorCode.AI_UNKNOWN.name(), e.getClass().getSimpleName(),
                    System.currentTimeMillis() - start);
            return new com.bank.aird.dto.ai.ModelConfigTestVO(false,
                    System.currentTimeMillis() - start, cfg.getModel(),
                    AiErrorCode.AI_UNKNOWN.name(),
                    AiErrorSanitizer.sanitize("调用异常：" + e.getClass().getSimpleName()));
        } finally {
            apiKey = null;   // 用完即弃
        }
    }

    /**
     * 把一次 ping 的结果翻成四档中文文案。
     *
     * <p>分档依据是「正文有没有」+「上游怎么解释」这两件事，因为它们是两个独立的事实：
     * 有没有产出是结果，finish_reason 是原因。旧实现把原因压成「是不是 length」一个布尔，
     * 于是 {@code stop} 和 {@code null} 都掉进同一个分支，被说成「达到 token 上限」。
     *
     * <p>四档都要出现的固定短语（{@code 模型未产出正文} / {@code 上游未返回 finish_reason} /
     * {@code 真实调用可能拿到空产物}）是给判据 grep 的锚点：文案可以改措辞，
     * 但这三件事必须能被机器认出来，否则下一个人改了文案就等于删掉了判据。
     *
     * @param resp        ping 拿到的上游响应
     * @param modelName   模型名，用于让用户知道是哪个配置出的这个问题
     */
    private static String pingMessage(AiResponse resp, String modelName) {
        boolean hasContent = resp.content() != null && !resp.content().isBlank();
        if (hasContent) {
            return "连通正常";
        }
        String reason = resp.finishReason();
        if (reason == null || reason.isBlank()) {
            return "连通正常，但上游未返回 finish_reason，且模型未产出正文："
                    + "只验证了鉴权与连通性，无法判断这次是「被预算截断」还是「模型自己没写」。"
                    + "模型 " + modelName + " 的真实调用可能拿到空产物，请核对网关是否透传该字段";
        }
        if ("length".equalsIgnoreCase(reason)) {
            return "连通正常；本次探测达到 token 上限（finish_reason=length），仅验证了鉴权与连通性。"
                    + "模型未产出正文，真实调用可能拿到空产物，可调大 max_tokens 后再试";
        }
        return "连通正常，但模型未产出正文（finish_reason=" + reason + "）：仅验证了鉴权与连通性。"
                + "上游表示已正常结束，不是预算不够，调大 max_tokens 不会改变结果。"
                + "真实调用可能拿到空产物，请检查模型 " + modelName + " 的推理链是否吃掉了全部输出";
    }
}
