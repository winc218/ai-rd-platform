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
    private final IdGenerator idGenerator;

    @Value("${app.autoloop.max-retry.default:3}")
    private int defaultMaxRetry;

    public AutoLoopOrchestrator(MockAiService mockAiService,
                                ArtifactResultService artifactResultService,
                                UserStoryRepository userStoryRepository,
                                StageBlockRecordRepository blockRecordRepository,
                                AiStructuredOutputService aiStructuredOutputService,
                                IdGenerator idGenerator) {
        this.mockAiService = mockAiService;
        this.artifactResultService = artifactResultService;
        this.userStoryRepository = userStoryRepository;
        this.blockRecordRepository = blockRecordRepository;
        this.aiStructuredOutputService = aiStructuredOutputService;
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
            StringBuilder reasonBuilder = new StringBuilder();
            for (UserStory story : stories) {
                boolean forceBlock = blockedStoryIds != null && blockedStoryIds.contains(story.getId());
                List<Map<String, Object>> fileResults =
                        mockAiService.generateFileResults(requirement, story, stage, round, forceBlock);
                // #5 多级容错解析链：AI 文件级结构化输出 L1~L5 解析 + 质量记录（L4/L5 需人工确认）
                fileResults = parseFileResults(requirement, stage, fileResults);
                artifactResultService.upsertAll(requirement.getId(), stage, story.getId(), fileResults, round);
                for (Map<String, Object> fr : fileResults) {
                    if (!Boolean.TRUE.equals(fr.get("passed"))) {
                        allPassed = false;
                        reasonBuilder.append(story.getCode()).append("/").append(fr.get("fileName")).append(" 未达标；");
                    }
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

    /** 将 AI 文件级结果经多级容错解析链提取（原单一 parse 由容错链替换），解析失败回退原对象。 */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> parseFileResults(Requirement requirement, MergedStageEnum stage,
                                                       List<Map<String, Object>> fileResults) {
        String stageKey = switch (stage) {
            case CODE_GEN_REVIEW -> AiStructuredOutputService.STAGE_CODE_GEN_REVIEW;
            case UNIT_TEST_VERIFY -> AiStructuredOutputService.STAGE_UNIT_TEST;
            case API_CASE_TEST -> AiStructuredOutputService.STAGE_API_CASE;
            default -> stage.name();
        };
        String raw = JsonUtil.toJson(fileResults);
        AiStructuredOutputService.StageParseResult<List<Map>> parsed =
                aiStructuredOutputService.parseStageList(stageKey, requirement.getId(), "mock-model",
                        raw, Map.class);
        if (parsed.value() != null) {
            return (List<Map<String, Object>>) (List<?>) parsed.value();
        }
        return fileResults;
    }
}
