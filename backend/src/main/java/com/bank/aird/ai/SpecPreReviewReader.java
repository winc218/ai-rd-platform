package com.bank.aird.ai;

import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.repository.SkillExecutionLogRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ③ 预评审的读侧：从留痕里挑出「针对当前需规版本、应当显示」的那一条。
 *
 * <p><b>为什么不是"最近一条 SPEC_REVIEW"</b>：预评审意见是针对**某一版需规**的。
 * 把 v1 的意见贴到 v2 的正文上，就是新造一条假话——而且是最难被发现的那种，
 * 因为界面看起来完全正常：有评分、有结论、有「评的是 v1」的小标签，只是它评的不是
 * 眼前这份正文。</p>
 *
 * <p><b>为什么不新建一张预评审结果表</b>：留痕里已经有全部事实（评分/结论/解析级别/
 * 是否需人工确认/针对哪一版）。再建一张就是第二个真相源，两边迟早不一致——这个项目
 * 已经在 {@code AiStagePolicy} 的「两份名单」上吃过一次亏（徽标与路由各一份，
 * 结果一真一假）。</p>
 *
 * <p>只回白名单字段，不回 {@code execResultJson} 原文与任何 prompt、key。</p>
 */
@Component
public class SpecPreReviewReader {

    /** 同一条需求最多往回看多少条留痕。够用且不会把整表拉进内存。 */
    private static final int LOOKBACK = 20;

    private final SkillExecutionLogRepository logRepository;

    public SpecPreReviewReader(SkillExecutionLogRepository logRepository) {
        this.logRepository = logRepository;
    }

    /**
     * 该需求**当前这一版需规**最近一条预评审留痕；没有则 {@code null}。
     *
     * @param specVersion 当前需规版本；为 {@code null} 时直接返回 {@code null}
     *                    （版本未知就无从证明意见适用于哪一版）
     */
    public Map<String, Object> latest(Long requirementId, Integer specVersion) {
        if (requirementId == null || specVersion == null) {
            return null;
        }
        List<SkillExecutionLog> rows = logRepository.findByRequirementIdAndStage(
                        requirementId, SkillStageEnum.SPEC_REVIEW.name(),
                        PageRequest.of(0, LOOKBACK, Sort.by(Sort.Direction.DESC, "id")))
                .getContent();
        return pickLatest(rows, specVersion);
    }

    /**
     * 纯函数：从若干条留痕里挑出「版本匹配且最新」的那一条，翻成展示用字段。
     *
     * <p>抽成纯函数是为了能对它做变异验证——把版本匹配去掉，跨版本用例必须红；
     * 如果这段逻辑埋在 service 里、只能靠起 Spring 才能跑，就没人会去注入验证它。</p>
     */
    static Map<String, Object> pickLatest(List<SkillExecutionLog> rows, Integer specVersion) {
        if (rows == null || rows.isEmpty() || specVersion == null) {
            return null;
        }
        SkillExecutionLog best = null;
        for (SkillExecutionLog row : rows) {
            if (row == null || !SkillStageEnum.SPEC_REVIEW.name().equals(row.getStage())) {
                continue;
            }
            Map<String, Object> result = JsonUtil.fromJson(row.getExecResultJson(), Map.class);
            if (result == null) {
                continue;
            }
            // 版本必须**严格相等**：老数据没有这个键（`result` 里为 null）时一律不认——
            // 无法证明它评的是哪一版，拿来充数就是拿"可能相关"当"确证相关"。
            Object rawVersion = result.get("specVersion");
            if (!(rawVersion instanceof Number n) || n.intValue() != specVersion) {
                continue;
            }
            if (best == null || idOf(row) > idOf(best)) {
                best = row;
            }
        }
        return best == null ? null : toView(best);
    }

    private static long idOf(SkillExecutionLog row) {
        return row.getId() == null ? Long.MIN_VALUE : row.getId();
    }

    private static Map<String, Object> toView(SkillExecutionLog row) {
        Map<String, Object> result = JsonUtil.fromJson(row.getExecResultJson(), Map.class);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("executionId", row.getId());
        out.put("specVersion", ((Number) result.get("specVersion")).intValue());
        out.put("aiMode", row.getAiMode() == null ? "UNKNOWN" : row.getAiMode());
        out.put("execStatus", row.getExecStatus());
        Instant at = row.getFinishedAt() != null ? row.getFinishedAt() : row.getStartedAt();
        out.put("executedAt", at);

        // 三态：键必须在，值可以为 null——前端靠 state 区分「不适用」与「不知道」。
        Object flag = result.get("needsHumanConfirm");
        String parseLevelState = row.getParseLevelState();
        out.put("needsHumanConfirm", flag instanceof Boolean b ? b : null);
        out.put("needsHumanConfirmState", AiThreeState.confirmStateOf(flag, parseLevelState));
        out.put("parseLevel", row.getParseLevel());
        out.put("parseLevelState", parseLevelState);

        // AI 只出建议，拍板权永远在人。这句不能因为"是从库里读的"就省略。
        out.put("finalDecisionBy", "HUMAN");

        boolean failed = AiRunRecorder.STATUS_FAILED.equals(row.getExecStatus());
        if (failed) {
            // 失败行没有评分与结论。**不许补 0 分**：那是把「不知道」写成「0 分」，
            // 前端会渲染成一个明确的差评，而实际是"这次没评出来"。
            Object message = result.get("message");
            if (message != null) {
                out.put("errorMessage", String.valueOf(message));
            }
            return out;
        }

        // 展示内容在**另一列**：`structured_output_json` 才是模型/演示产出的正文
        // （`AiRunRecorder.recordSuccess` 的 rawOutput 落在那里），
        // `exec_result_json` 只有元数据（版本 / 三态 / 失败原因）。
        //
        // 只读元数据列的话，页面会出现「刷新前有评分和问题清单、刷新后只剩一个空壳意见」
        // ——同一份意见，刷新前后内容不一样，这本身就是新的不一致。
        Map<String, Object> structured = JsonUtil.fromJson(row.getStructuredOutputJson(), Map.class);
        if (structured != null) {
            putIfPresent(out, "score", structured.get("score"));
            putIfPresent(out, "decision", structured.get("decision"));
            putIfPresent(out, "summary", structured.get("summary"));
            putIfPresent(out, "issues", structured.get("issues"));
            putIfPresent(out, "suggestions", structured.get("suggestions"));
        }
        return out;
    }

    private static void putIfPresent(Map<String, Object> out, String key, Object value) {
        if (value != null) {
            out.put(key, value);
        }
    }
}
