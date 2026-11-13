package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.ReviewRecord;
import com.bank.aird.repository.ReviewRecordRepository;
import com.bank.aird.service.parse.AiStructuredOutputService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 需求评审服务：AI 可行性评审产出 + 人工评审富文本保存 + 评审文档导出。
 *
 * <p><b>#5 接入（07 §26.6）</b>：① 需求评审的 AI 结构化输出（评分 {@code score} / 问题项 {@code issues[]}）
 * 经 {@link AiStructuredOutputService} 多级容错解析链（L1~L5）提取并记录解析质量，
 * 命中 L4/L5 标「需人工确认」（原单一 parse 由容错链替换）。</p>
 */
@Service
public class ReviewService {

    private final ReviewRecordRepository reviewRecordRepository;
    private final MockAiService mockAiService;
    private final HtmlSanitizerService sanitizer;
    private final AiStructuredOutputService aiStructuredOutputService;
    /** v1.2：AI 门面（模式判定用；真实模式解析失败必须抛错，不得沿用旧对象）。 */
    private final com.bank.aird.ai.AiGateway aiGateway;
    /** v1.2：产物签名组装（review/spec/report 共用）。 */
    private final com.bank.aird.ai.AiArtifactSignature aiArtifactSignature;
    private final IdGenerator idGenerator;

    public ReviewService(ReviewRecordRepository reviewRecordRepository, MockAiService mockAiService,
                         HtmlSanitizerService sanitizer,
                         AiStructuredOutputService aiStructuredOutputService,
                         com.bank.aird.ai.AiGateway aiGateway,
                         com.bank.aird.ai.AiArtifactSignature aiArtifactSignature,
                         IdGenerator idGenerator) {
        this.reviewRecordRepository = reviewRecordRepository;
        this.mockAiService = mockAiService;
        this.sanitizer = sanitizer;
        this.aiStructuredOutputService = aiStructuredOutputService;
        this.aiGateway = aiGateway;
        this.aiArtifactSignature = aiArtifactSignature;
        this.idGenerator = idGenerator;
    }

    /** 执行 AI 可行性评审并落库（同时回填需求评分字段）。 */
    @Transactional
    public ReviewRecord runAiReview(Requirement requirement) {
        // v1.2：生成入口必须走 AiGateway 门面（对照 ④ 的同类缺陷：直调 mockAiService 会让
        // 「applied=true 但实际跑 Mock」的造假风险重现）
        com.bank.aird.ai.AiCallContext aiCtx = com.bank.aird.ai.AiCallContext.of(
                com.bank.aird.enums.SkillStageEnum.REQUIREMENT_REVIEW,
                com.bank.aird.enums.MergedStageEnum.REQUIREMENT_REVIEW, requirement.getId());
        com.bank.aird.ai.AiResult<com.bank.aird.ai.model.ReviewOutput> aiResult =
                aiGateway.review(aiCtx, requirement);
        com.bank.aird.ai.model.ReviewOutput out = aiResult.value();
        // v1.2：<b>不再重复解析</b>。门面（RealAiGateway / MockAiGateway）内部已完成
        // 「调用 → 解析链 → fail-closed」全过程：成功后 aiResult.value() 就是解析结果，
        // 失败已在门面内抛异常。此前这里再调一次 parseStage 会通过 ParseQualityRecorder
        // 多写一条空留痕（aiMode=null、latencyMs=0、无 token），导致
        // 「每次评审产生两条记录」且按阶段聚合成本时多算一次。
        boolean realCall = aiResult.meta() != null
                && aiResult.meta().mode() == com.bank.aird.ai.AiMode.REAL;
        if (out == null) {
            // 兜底：门面返回空值（理论上不应发生）。真实模式按 fail-closed 处理，
            // 绝不沿用旧对象伪造成功。
            if (realCall) {
                throw new com.bank.aird.ai.AiOutputInvalidException(
                        "模型输出为空，无法解析为评审结构；请重试或改为人工评审（真实模式不沿用旧对象）");
            }
            throw new com.bank.aird.ai.AiOutputInvalidException("评审产出为空，请重试");
        }
        ReviewRecord record = new ReviewRecord();
        record.setId(idGenerator.nextId());
        record.setRequirementId(requirement.getId());
        record.setScore(out.score());
        record.setDimensionsJson(JsonUtil.toJson(out.dimensions()));
        record.setP0IssuesJson(JsonUtil.toJson(out.p0Issues()));
        record.setP1IssuesJson(JsonUtil.toJson(out.p1Issues()));
        record.setP0OpenCount(out.p0Open());
        record.setP1OpenCount(out.p1Open());
        record.setDecision(out.decision());
        record.setReviewOpinion(out.reviewOpinion());
        record.setModificationSuggestionsJson(JsonUtil.toJson(out.modificationSuggestions()));
        record.setClarificationQuestionsJson(JsonUtil.toJson(out.clarificationQuestions()));
        // v1.2：必须回填 aiMode 与 skillRunId，否则落到实体默认值 "MOCK"、签名条缺
        // modelName/tokens/耗时/Skill 版本，导致「真实 AI 跑了 24 秒、页面却显示
        // 『演示生成器 · 内容为拟真产出』」——用户会被误导，H1/H2 判据也无法核对。
        record.setAiMode(aiResult.meta() != null && aiResult.meta().mode() != null
                ? aiResult.meta().mode().name() : null);
        record.setSkillRunId(aiResult.meta() == null ? null : aiResult.meta().runId());
        record.setCreatedAt(Instant.now());
        record.setUpdatedAt(Instant.now());
        reviewRecordRepository.save(record);

        requirement.setTotalScore(out.score());
        requirement.setP0Unclosed(out.p0Open());
        requirement.setP1Unclosed(out.p1Open());
        requirement.setDecision(out.decision());
        return record;
    }

    public ReviewRecord latestOf(Long requirementId) {
        return reviewRecordRepository.findTopByRequirementIdOrderByCreatedAtDesc(requirementId)
                .orElseThrow(() -> BusinessException.notFound("该需求暂无评审记录"));
    }

    /** 保存人工评审富文本（XSS 清洗后存储）。 */
    @Transactional
    public ReviewRecord saveRichContent(Long requirementId, String html, Long editorId) {
        ReviewRecord record = latestOf(requirementId);
        record.setRichContent(sanitizer.sanitize(html));
        record.setReviewerId(editorId);
        record.setUpdatedAt(Instant.now());
        return reviewRecordRepository.save(record);
    }

    /** 导出评审文档（HTML，含 AI 评审意见 + 人工评审意见）。 */
    public String exportReviewHtml(Requirement requirement) {
        ReviewRecord record = latestOf(requirement.getId());
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"UTF-8\"><title>评审记录-")
                .append(escape(requirement.getTitle())).append("</title>")
                .append("<style>body{font-family:'Microsoft YaHei',sans-serif;max-width:900px;margin:24px auto;padding:0 16px;color:#222}")
                .append("h1{font-size:22px}h2{font-size:17px;border-left:4px solid #1b4a8b;padding-left:8px;margin-top:24px}")
                .append("table{border-collapse:collapse;width:100%}td,th{border:1px solid #ddd;padding:8px;font-size:14px}")
                .append(".meta{color:#666;font-size:13px}</style></head><body>");
        sb.append("<h1>《").append(escape(requirement.getTitle())).append("》评审记录</h1>");
        sb.append("<p class=\"meta\">需求编号：").append(escape(requirement.getCode()))
                .append("　评审时间：").append(record.getCreatedAt()).append("</p>");
        sb.append("<h2>一、需求基本信息</h2><table>")
                .append("<tr><th>总分</th><th>P0 未闭环</th><th>P1 未闭环</th><th>评审结论</th></tr><tr>")
                .append("<td>").append(record.getScore()).append("</td>")
                .append("<td>").append(record.getP0OpenCount()).append("</td>")
                .append("<td>").append(record.getP1OpenCount()).append("</td>")
                .append("<td>").append(record.getDecision() == null ? "-" : record.getDecision().getLabel()).append("</td>")
                .append("</tr></table>");
        sb.append("<h2>二、AI 评审意见</h2><p>").append(escape(record.getReviewOpinion())).append("</p>");
        sb.append("<h3>修改建议</h3><ul>");
        for (String s : JsonUtil.toStringList(record.getModificationSuggestionsJson())) {
            sb.append("<li>").append(escape(s)).append("</li>");
        }
        sb.append("</ul><h3>待澄清问题</h3><ul>");
        for (String q : JsonUtil.toStringList(record.getClarificationQuestionsJson())) {
            sb.append("<li>").append(escape(q)).append("</li>");
        }
        sb.append("</ul>");
        sb.append("<h2>三、人工评审意见</h2>");
        sb.append(record.getRichContent() == null || record.getRichContent().isBlank()
                ? "<p class=\"meta\">（暂未填写人工评审内容）</p>" : record.getRichContent());
        sb.append("</body></html>");
        return sb.toString();
    }

    /** 评审记录 VO。 */
    public Map<String, Object> toVO(ReviewRecord r) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", r.getId());
        vo.put("requirementId", r.getRequirementId());
        vo.put("score", r.getScore());
        vo.put("dimensions", r.getDimensionsJson());
        vo.put("p0Issues", JsonUtil.toStringList(r.getP0IssuesJson()));
        vo.put("p1Issues", JsonUtil.toStringList(r.getP1IssuesJson()));
        vo.put("p0OpenCount", r.getP0OpenCount());
        vo.put("p1OpenCount", r.getP1OpenCount());
        vo.put("decision", r.getDecision());
        vo.put("decisionLabel", r.getDecision() == null ? null : r.getDecision().getLabel());
        vo.put("reviewOpinion", r.getReviewOpinion());
        vo.put("modificationSuggestions", JsonUtil.toStringList(r.getModificationSuggestionsJson()));
        vo.put("clarificationQuestions", JsonUtil.toStringList(r.getClarificationQuestionsJson()));
        vo.put("richContent", r.getRichContent());
        vo.put("createdAt", r.getCreatedAt());
        // v1.2：产物签名（前端签名条一次拿到，避免 N+1）
        vo.put("aiMode", r.getAiMode() == null ? "MOCK" : r.getAiMode());
        vo.put("signature", aiArtifactSignature.of(r.getAiMode(), r.getSkillRunId(), r.getCreatedAt()));
        return vo;
    }

    private String escape(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
