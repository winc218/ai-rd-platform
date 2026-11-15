package com.bank.aird.service;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageBlockRecord;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.StageBlockRecordRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.parse.AiStructuredOutputService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 自闭环编排器（⑤⑥⑦）：生成 → 自动评审/执行 → 判定 → 失败自动修复重试 → 仍失败阻断。
 *
 * <p>编排器不直接改需求状态：返回 PASS/BLOCK 结论，由调用方经
 * {@link StateMachineService#transition} 落状态。</p>
 *
 * <p><b>#5 接入（07 §26.6）</b>：⑤ 代码评审 / ⑥ 单测 / ⑦ 接口案例 的 AI 文件级结构化输出经
 * {@link AiStructuredOutputService} 多级容错解析链（L1~L5）提取并记录解析质量（L4/L5 需人工确认）。</p>
 */
@Service
public class AutoLoopOrchestrator {

    public enum Outcome { PASS, BLOCK }

    public record LoopResult(Outcome outcome, int rounds, int maxRetry, String reason) {
    }

    private final MockAiService mockAiService;
    private final ArtifactResultService artifactResultService;
    private final UserStoryRepository userStoryRepository;
    private final StageBlockRecordRepository blockRecordRepository;
    private final AiStructuredOutputService aiStructuredOutputService;
    /** v1.2：AI 门面（模式判定用；真实模式解析失败必须抛错，不得沿用旧对象）。 */
    private final com.bank.aird.ai.AiGateway aiGateway;
    private final IdGenerator idGenerator;
    /** ⑥⑦ 门禁的唯一判定处（文件级 + 覆盖率，与 ⑧ 报告同源）。 */
    private final StageGate stageGate;

    @Value("${app.autoloop.max-retry.default:3}")
    private int defaultMaxRetry;

    public AutoLoopOrchestrator(MockAiService mockAiService,
                                ArtifactResultService artifactResultService,
                                UserStoryRepository userStoryRepository,
                                StageBlockRecordRepository blockRecordRepository,
                                AiStructuredOutputService aiStructuredOutputService,
                                com.bank.aird.ai.AiGateway aiGateway,
                                StageGate stageGate,
                                IdGenerator idGenerator) {
        this.mockAiService = mockAiService;
        this.artifactResultService = artifactResultService;
        this.userStoryRepository = userStoryRepository;
        this.blockRecordRepository = blockRecordRepository;
        this.aiStructuredOutputService = aiStructuredOutputService;
        this.aiGateway = aiGateway;
        this.stageGate = stageGate;
        this.idGenerator = idGenerator;
    }

    /** 重试上限三级解析：需求级覆盖 > 阶段级默认 > 全局默认（阶段级暂未配置化，走全局）。 */
    public int resolveMaxRetry(Requirement requirement, MergedStageEnum stage) {
        if (requirement.getAutoloopMaxRetry() != null && requirement.getAutoloopMaxRetry() > 0) {
            return requirement.getAutoloopMaxRetry();
        }
        return defaultMaxRetry;
    }

    /**
     * 模式判定前置（对齐 07 §3.3）：**仅模式A 进入自闭环**，模式B 走 {@code LocalAgentGenCoordinator}。
     *
     * <p>本方法只做模式判定，不改变 {@link #run} 的既有行为与既有测试断言。</p>
     */
    public boolean entersAutoLoop(com.bank.aird.enums.CodeGenMode mode) {
        return mode != com.bank.aird.enums.CodeGenMode.LOCAL;
    }

    /**
     * 执行自闭环（全量故事）。
     *
     * @param blockedStoryIds 演示/测试用：这些故事含「永不达标」文件（强制阻断）
     */
    public LoopResult run(Requirement requirement, MergedStageEnum stage, List<Long> blockedStoryIds) {
        return run(requirement, stage, blockedStoryIds, null);
    }

    /**
     * 执行自闭环（可限定只返工指定故事）。
     *
     * @param blockedStoryIds 演示/测试用：这些故事含「永不达标」文件（强制阻断）
     * @param onlyStoryIds    只返工这些故事（null/空 = 全量）。⑧ {@code RETEST_STORY} 与
     *                        ⑫⑬ 退回重跑使用：未列入的故事其 {@code artifact_result.retry_round}
     *                        保持不变（设计意图，非缺陷）
     */
    public LoopResult run(Requirement requirement, MergedStageEnum stage, List<Long> blockedStoryIds,
                          List<Long> onlyStoryIds) {
        if (!stage.isAutoLoop()) {
            throw new IllegalArgumentException("非自闭环阶段: " + stage);
        }
        int maxRetry = resolveMaxRetry(requirement, stage);
        List<UserStory> stories = selectStories(requirement.getId(), onlyStoryIds);
        String lastReason = null;
        for (int round = 0; round <= maxRetry; round++) {
            boolean allPassed = true;
            boolean anyFileResults = false;
            StringBuilder reasonBuilder = new StringBuilder();
            for (UserStory story : stories) {
                boolean forceBlock = blockedStoryIds != null && blockedStoryIds.contains(story.getId());
                // v1.2：生成入口走 AiGateway 门面。直调 mockAiService 会造成
                // 「runtime-status 声称真实、实际跑 Mock」的造假风险（真实事故）。
                com.bank.aird.ai.AiCallContext aiCtx = new com.bank.aird.ai.AiCallContext(
                        generateStageOf(stage), stage, requirement.getId(),
                        null, round, null);
                com.bank.aird.ai.AiResult<List<Map<String, Object>>> aiResult =
                        aiGateway.fileResults(aiCtx, requirement, story, stage, round, forceBlock);
                List<Map<String, Object>> fileResults = aiResult.value();
                // #5 多级容错解析链：AI 文件级结构化输出 L1~L5 解析 + 质量记录（L4/L5 需人工确认）
                fileResults = parseFileResults(requirement, stage, fileResults, aiResult);
                if (!fileResults.isEmpty()) {
                    anyFileResults = true;
                }
                artifactResultService.upsertAll(requirement.getId(), stage, story.getId(), fileResults, round);
                // 文件级判定也走 StageGate，不再在这里裸读 fr.get("passed")。
                // 这样「阶段过不过」只有一处出口，且与 ⑥⑦ 的覆盖率门禁合成同一个 GateResult。
                GateResult fileGate = stageGate.judgeFiles(fileResults);
                if (!fileGate.passed()) {
                    allPassed = false;
                    reasonBuilder.append(story.getCode()).append("：").append(fileGate.detail()).append("；");
                }
            }
            // 轮末：覆盖率门禁。与 ⑧ 报告读同一次聚合、同一个 CoverageGate.judge——
            // 报告写「未采集」时，这里必然不是 PASS（AC-37）。
            //
            // 只在**本阶段真的产出过文件级结果**时才判覆盖率：需求没有任何故事、这个阶段
            // 压根没跑过时，「覆盖率为空」不是「采集失败」，而是「没有东西可覆盖」。
            // 那种情况沿用既有语义（空阶段直接通过），否则一个空需求的演示链路会被卡在 ⑥，
            // 而用户对此无能为力。有产物但缺指标，才是真正需要阻断的那种「未采集」。
            if (anyFileResults) {
                GateResult coverageGate = stageGate.judgeCoverage(stage, requirement.getId());
                if (!coverageGate.passed()) {
                    allPassed = false;
                    reasonBuilder.append(coverageGate.detail()).append("；");
                }
            }
            if (allPassed) {
                return new LoopResult(Outcome.PASS, round, maxRetry, null);
            }
            lastReason = stage.getLabel() + "第 " + (round + 1) + " 轮仍未通过：" + reasonBuilder;
            // 未通过 → 将 lastReason 注入下一轮（Mock 中体现为 round 递增改善通过率）
        }
        // 达上限仍不通过 → 阻断
        StageBlockRecord record = new StageBlockRecord();
        record.setId(idGenerator.nextId());
        record.setRequirementId(requirement.getId());
        record.setStage(stage);
        record.setReason(lastReason);
        record.setRetryRounds(maxRetry);
        record.setMaxRetryRounds(maxRetry);
        record.setCreatedAt(Instant.now());
        blockRecordRepository.save(record);
        return new LoopResult(Outcome.BLOCK, maxRetry, maxRetry, lastReason);
    }

    /** 当前版故事，或仅限指定故事（指定集合为空/全不匹配时回退全量，避免空跑「假通过」）。 */
    private List<UserStory> selectStories(Long requirementId, List<Long> onlyStoryIds) {
        List<UserStory> stories = userStoryRepository.findByRequirementId(requirementId);
        if (onlyStoryIds == null || onlyStoryIds.isEmpty()) {
            return stories;
        }
        List<UserStory> filtered = stories.stream()
                .filter(s -> onlyStoryIds.contains(s.getId()))
                .toList();
        return filtered.isEmpty() ? stories : filtered;
    }

    /**
     * 将 AI 文件级结果经多级容错解析链提取。
     *
     * <p><b>v1.2 fail-closed（B2）</b>：Mock 模式下解析失败回退原对象无副作用（对象本身就是 Mock 产物）；
     * 真实模式下回退等于<b>伪造成功</b>——用户看到的是"模型产出的文件"，实际是回显输入。
     * 因此按模式分流：Mock 回退，真实抛错。</p>
     */
    @SuppressWarnings("unchecked")
    /**
     * ⑤⑥⑦ 文件级结果的<b>兜底校验</b>（v1.2 已简化）。
     *
     * <p><b>为什么不再做二次解析（P1 修复）</b>：门面（{@code RealAiGateway.fileResults} /
     * {@code MockAiGateway.fileResults}）内部已完成「调用 → 解析链 → fail-closed」全过程，
     * {@code aiResult.value()} 就是解析后的结构化结果。此前这里把 value 再序列化回 JSON 重新过一遍
     * 解析链，遇到嵌套 Map（{@code metrics} 等）会丢类型信息，导致 <b>Mock 产出也降级到 L5</b>
     * → 抛异常 → 任务失败 → 需求卡死。这是真实事故的根因。</p>
     *
     * <p>现在只做空值兜底：门面返回 null 时按模式决定（真实 fail-closed / Mock 视为空结果）。</p>
     */
    private List<Map<String, Object>> parseFileResults(Requirement requirement, MergedStageEnum stage,
                                                       List<Map<String, Object>> fileResults,
                                                       com.bank.aird.ai.AiResult<List<Map<String, Object>>> aiResult) {
        if (fileResults != null) {
            return fileResults;
        }
        boolean real = aiResult != null && aiResult.meta() != null
                && aiResult.meta().mode() == com.bank.aird.ai.AiMode.REAL;
        if (real) {
            throw new com.bank.aird.ai.AiOutputInvalidException(
                    "模型未返回可用的文件级结果（" + stage.getLabel() + "），真实模式不沿用旧对象");
        }
        return List.of();
    }

    /** ⑤⑥⑦ 流程阶段 → 生成侧 Skill 阶段（评审侧由门面内部再调一次）。 */
    private static com.bank.aird.enums.SkillStageEnum generateStageOf(MergedStageEnum stage) {
        return switch (stage) {
            case CODE_GEN_REVIEW -> com.bank.aird.enums.SkillStageEnum.CODE_GENERATE;
            case UNIT_TEST_VERIFY -> com.bank.aird.enums.SkillStageEnum.UNIT_TEST_GENERATE;
            case API_CASE_TEST -> com.bank.aird.enums.SkillStageEnum.API_CASE_GENERATE;
            default -> throw new IllegalArgumentException("非自闭环阶段: " + stage);
        };
    }
}
