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
    private final IdGenerator idGenerator;

    public ReviewService(ReviewRecordRepository reviewRecordRepository, MockAiService mockAiService,
                         HtmlSanitizerService sanitizer,
                         AiStructuredOutputService aiStructuredOutputService,
                         IdGenerator idGenerator) {
        this.reviewRecordRepository = reviewRecordRepository;
        this.mockAiService = mockAiService;
        this.sanitizer = sanitizer;
        this.aiStructuredOutputService = aiStructuredOutputService;
        this.idGenerator = idGenerator;
    }

    /** 执行 AI 可行性评审并落库（同时回填需求评分字段）。 */
    @Transactional
    public ReviewRecord runAiReview(Requirement requirement) {
        MockAiService.ReviewOutput out = mockAiService.generateReview(requirement);
        // #5 多级容错解析链：AI 原始文本 → L1~L5 解析（评审评分/意见）；命中 L4/L5 需人工确认（§26.5/§26.6）
        String raw = JsonUtil.toJson(out);
        AiStructuredOutputService.StageParseResult<MockAiService.ReviewOutput> parsed =
                aiStructuredOutputService.parseStage(AiStructuredOutputService.STAGE_REQ_REVIEW,
                        requirement.getId(), "mock-model", raw, MockAiService.ReviewOutput.class);
        if (parsed.value() != null) {
            out = parsed.value();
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
        return vo;
    }

    private String escape(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
