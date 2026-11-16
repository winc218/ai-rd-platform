package com.bank.aird.ai;

import com.bank.aird.common.JsonUtil;
import com.bank.aird.dto.ai.AiExecutionVO;
import com.bank.aird.dto.repo.PageVO;
import com.bank.aird.entity.Skill;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.repository.SkillRepository;
import com.bank.aird.repository.SkillVersionRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 执行留痕只读查询（方案 §8）+ §7.3 的 {@code needsHumanConfirm} 判定。
 *
 * <p><b>为什么需要这个类</b>：产品查出的三处现状问题之一是「{@code needsHumanConfirm} 算出来了
 * 但没人读」——平台会在模型输出不可信时"默默当成功"。它就是那个消费者；同时给前端提供
 * "一眼可见真实生效"的证据（阶段/Skill 版本/模型/token/耗时）。</p>
 *
 * <p><b>永不返回</b>：任何 header、任何 key 片段、{@code apiKeyEnc}。</p>
 */
@Service
public class AiRunQueryService {

    private static final int MAX_PROMPT_CHARS = 4000;
    private static final int MAX_OUTPUT_CHARS = 8000;

    private final SkillExecutionLogRepository logRepository;
    private final SkillRepository skillRepository;
    private final SkillVersionRepository skillVersionRepository;

    public AiRunQueryService(SkillExecutionLogRepository logRepository,
                             SkillRepository skillRepository,
                             SkillVersionRepository skillVersionRepository) {
        this.logRepository = logRepository;
        this.skillRepository = skillRepository;
        this.skillVersionRepository = skillVersionRepository;
    }

    /**
     * §7.3：该需求在该卡点阶段是否有「需人工确认」的 AI 产物。
     *
     * <p>取该需求在该阶段最近一条<b>成功的留痕</b>，读 {@code exec_result_json.needsHumanConfirm}。
     * 查不到记录（例如纯 Mock 播种、或还没跑过 AI）→ 返回 false，不阻塞既有流程。</p>
     *
     * <p>卡点阶段到 Skill 阶段的映射：①③④⑧ 一一对应；⑤⑥⑦ 取「评审」那个 Skill 的留痕
     * （评审才是把关环节）。</p>
     */
    public Boolean needsHumanConfirm(Long requirementId, MergedStageEnum stage) {
        if (requirementId == null || stage == null) {
            return false;
        }
        List<String> skillStages = skillStagesOf(stage);
        List<SkillExecutionLog> rows = logRepository
                .findByRequirementIdOrderByIdAsc(requirementId);
        for (int i = rows.size() - 1; i >= 0; i--) {   // 倒序找最近一条
            SkillExecutionLog row = rows.get(i);
            if (row.getStage() == null || !skillStages.contains(row.getStage())) {
                continue;
            }
            if (row.getExecStatus() == null
                    || AiRunRecorder.STATUS_FAILED.equals(row.getExecStatus())) {
                continue;
            }
            Map<String, Object> result = JsonUtil.fromJson(row.getExecResultJson(), Map.class);
            if (result == null) {
                continue;
            }
            Object flag = result.get("needsHumanConfirm");
            // 与展示路径（toVo）用同一个推导出口，不再各写一套。
            // 以前这里是 `if (flag instanceof Boolean b) return b; return Boolean.TRUE;`：
            // 键缺失时一律答「要拦」，看似保守，实际把 NOT_APPLICABLE（该阶段根本没有解析链，
            // 写侧 parseStateOfSuccess(null) 明确知道）也当成「不知道」——
            // ⑪ TEST_REPORT、② specMarkdown、④ 结构化适配分支都是 recordSuccess(..., null, null, null)
            // 落库，永远不写这个键，于是每次确认都被 StageConfirmService 抛 409，
            // 而展示路径同时告诉前端「不适用」，两边打架。
            // 三态各自的答案：DECIDED → 按 flag；NOT_APPLICABLE → 不拦；UNKNOWN → 拦（真·漏写）。
            String state = AiThreeState.confirmStateOf(flag, row.getParseLevelState());
            if (AiThreeState.DECIDED.equals(state)) {
                // 最近一条已有明确结论 → 以它为准，继续往前找会把已解决的问题翻出来
                return (Boolean) flag;
            }
            if (AiThreeState.NOT_APPLICABLE.equals(state)) {
                return Boolean.FALSE;
            }
            // UNKNOWN：写的人没说，读的人不能替他答「不需要确认」。
            // 这里是门禁，答错的代价是放行一个本该拦下的确认；答「要拦」的代价只是多点一次勾。
            return Boolean.TRUE;
        }
        // 整个阶段一条成功留痕都没有（还没跑过 AI）：这是「不适用」，不是「不知道」。
        return null;
    }

    /** 流程阶段 → 需要检查的 Skill 阶段（评审优先）。 */
    private static List<String> skillStagesOf(MergedStageEnum stage) {
        return switch (stage) {
            case REQUIREMENT_REVIEW -> List.of(SkillStageEnum.REQUIREMENT_REVIEW.name());
            case SPEC_GENERATE -> List.of(SkillStageEnum.SPEC_GENERATE.name());
            case SPEC_REVIEW -> List.of(SkillStageEnum.SPEC_REVIEW.name());
            case FEATURE_STORY -> List.of(SkillStageEnum.FEATURE_STORY_GENERATE.name());
            case CODE_GEN_REVIEW -> List.of(SkillStageEnum.CODE_REVIEW.name(),
                    SkillStageEnum.CODE_GENERATE.name());
            case UNIT_TEST_VERIFY -> List.of(SkillStageEnum.UNIT_TEST_VERIFY.name(),
                    SkillStageEnum.UNIT_TEST_GENERATE.name());
            case API_CASE_TEST -> List.of(SkillStageEnum.API_TEST.name(),
                    SkillStageEnum.API_CASE_GENERATE.name());
            case TEST_REPORT -> List.of(SkillStageEnum.TEST_REPORT.name());
        };
    }

    /** 分页列表（不返回大字段）。 */
    public PageVO<AiExecutionVO> page(Long requirementId, String stage, String aiMode,
                                      int page, int size) {
        int p = Math.max(1, page);
        int s = Math.min(100, Math.max(1, size));
        PageRequest req = PageRequest.of(p - 1, s, Sort.by(Sort.Direction.DESC, "id"));
        // 过滤下沉到 SQL（见 SkillExecutionLogRepository 的说明）：旧实现先整页查、
        // 再用 stream 过滤，total 却用未过滤的值，导致加了 stage 后前端分页器算出多页、翻页即空白。
        String stageFilter = (stage == null || stage.isBlank()) ? null : stage;
        String modeFilter = (aiMode == null || aiMode.isBlank()) ? null : aiMode;
        Page<SkillExecutionLog> result;
        if (stageFilter != null && modeFilter != null) {
            result = logRepository.findByRequirementIdAndStageAndAiMode(
                    requirementId, stageFilter, modeFilter, req);
        } else if (stageFilter != null) {
            result = logRepository.findByRequirementIdAndStage(requirementId, stageFilter, req);
        } else if (modeFilter != null) {
            result = logRepository.findByRequirementIdAndAiMode(requirementId, modeFilter, req);
        } else {
            result = logRepository.findByRequirementId(requirementId, req);
        }
        List<AiExecutionVO> records = result.getContent().stream()
                .map(r -> toVo(r, false))
                .toList();
        return new PageVO<>(records, result.getTotalElements(), p, s);
    }

    /** 详情（大字段截断，永不回 key）。 */
    public AiExecutionVO detail(Long id) {
        SkillExecutionLog row = logRepository.findById(id)
                .orElseThrow(() -> com.bank.aird.common.BusinessException.notFound("执行记录不存在: " + id));
        return toVo(row, true);
    }

    private AiExecutionVO toVo(SkillExecutionLog r, boolean withDetail) {
        String stageName = stageNameOf(r.getStage());
        String skillCode = null;
        String skillVersion = null;
        if (r.getSkillId() != null) {
            Skill skill = skillRepository.findById(r.getSkillId()).orElse(null);
            skillCode = skill == null ? null : skill.getSkillCode();
        }
        if (r.getSkillVersionId() != null) {
            skillVersion = skillVersionRepository.findById(r.getSkillVersionId())
                    .map(v -> v.getVersion()).orElse(null);
        }
        Map<String, Object> result = JsonUtil.fromJson(r.getExecResultJson(), Map.class);
        Object flag = result == null ? null : result.get("needsHumanConfirm");
        // 与门禁 :58 用同一条推导（AiThreeState.confirmStateOf），不再各写一套。
        // 以前这里是 `result != null && Boolean.TRUE.equals(...)`：键缺失、失败行、null JSON
        // 统统短路成 false —— 那正是把「不知道」答成「不需要」的同一处 fail-open，
        // 只是它落在展示路径上，没人拿它拦门而已。
        Boolean needsHumanConfirm = flag instanceof Boolean b ? b : null;
        String parseLevelState = r.getParseLevelState();
        String needsHumanConfirmState = AiThreeState.confirmStateOf(flag, parseLevelState);
        // 失败原因：留痕时已过 AiErrorSanitizer（去 key/Bearer、截断 1200），这里不再二次加工。
        // 只有失败行才有 message，成功行为 null——前端据此决定是否显示「失败原因」。
        String errorMessage = null;
        if (result != null && result.get("message") != null) {
            errorMessage = String.valueOf(result.get("message"));
        }
        // 写侧 @see RealAiGateway.java:494/:497 —— specVersion 与 retried 只在「知道」时才写键，
        // 所以读侧也只能「有就转述、没有就 null」。补 0 / 补 false 都是替写的人编事实：
        // specVersion=0 会显示成「评的是 v0」，retried=false 会显示成「确认没重试过」。
        Integer specVersion = null;
        if (result != null && result.get("specVersion") instanceof Number n) {
            specVersion = n.intValue();
        }
        Boolean retried = null;
        if (result != null && result.get("retried") instanceof Boolean b) {
            retried = b;
        }

        String prompt = null;
        boolean promptTruncated = false;
        String output = null;
        boolean outputTruncated = false;
        if (withDetail) {
            String rp = r.getRenderedPrompt();
            if (rp != null) {
                promptTruncated = rp.length() > MAX_PROMPT_CHARS;
                prompt = promptTruncated ? rp.substring(0, MAX_PROMPT_CHARS) : rp;
            }
            String so = r.getStructuredOutputJson();
            if (so != null) {
                outputTruncated = so.length() > MAX_OUTPUT_CHARS;
                output = outputTruncated ? so.substring(0, MAX_OUTPUT_CHARS) : so;
            }
        }
        return new AiExecutionVO(r.getId(), r.getStage(), stageName, skillCode, skillVersion,
                r.getModelName(), r.getAiMode(), r.getExecStatus(), r.getParseLevel(), parseLevelState,
                needsHumanConfirm, needsHumanConfirmState, r.getLatencyMs(), r.getParseCostMs(),
                r.getPromptTokens(), r.getCompletionTokens(), r.getFinishReason(), r.getErrorCode(),
                errorMessage, specVersion, retried, r.getRound(), r.getStartedAt(), r.getFinishedAt(),
                prompt, promptTruncated, output, outputTruncated);
    }

    private static String stageNameOf(String stage) {
        if (stage == null) {
            return null;
        }
        for (SkillStageEnum s : SkillStageEnum.values()) {
            if (s.name().equals(stage)) {
                return s.getLabel();
            }
        }
        return stage;
    }

    /** 按阶段聚合成本（token 合计 + 调用次数），给"按阶段算成本"的需求兜底。 */
    public Map<String, Object> costByStage(Long requirementId) {
        List<SkillExecutionLog> rows = logRepository.findByRequirementIdOrderByIdAsc(requirementId);
        Map<String, long[]> agg = new HashMap<>();
        for (SkillExecutionLog r : rows) {
            String key = r.getStage() == null ? "UNKNOWN" : r.getStage();
            long[] v = agg.computeIfAbsent(key, k -> new long[3]);
            v[0]++;
            v[1] += r.getPromptTokens() == null ? 0 : r.getPromptTokens();
            v[2] += r.getCompletionTokens() == null ? 0 : r.getCompletionTokens();
        }
        Map<String, Object> out = new HashMap<>();
        agg.forEach((k, v) -> out.put(k, Map.of("calls", v[0], "promptTokens", v[1],
                "completionTokens", v[2], "totalTokens", v[1] + v[2])));
        return out;
    }
}
