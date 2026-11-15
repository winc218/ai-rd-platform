package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SpecDocument;
import com.bank.aird.entity.Template;
import com.bank.aird.enums.DocStatus;
import com.bank.aird.enums.TemplateType;
import com.bank.aird.repository.SpecDocumentRepository;
import com.bank.aird.repository.TemplateRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 需规文档服务：AI 生成 / 在线编辑 / 导出决策（有模板→docx 占位符填充，无模板→Markdown）。
 */
@Service
public class SpecDocService {

    private final SpecDocumentRepository specDocumentRepository;
    private final TemplateRepository templateRepository;
    private final MockAiService mockAiService;
    private final HtmlSanitizerService sanitizer;
    /** v1.2：AI 门面（Mock 委托 / 真实按 Skill 装配）。保留 mockAiService 供演示播种直连。 */
    private final com.bank.aird.ai.AiGateway aiGateway;
    /** v1.2：产物签名组装。 */
    private final com.bank.aird.ai.AiArtifactSignature aiArtifactSignature;
    private final IdGenerator idGenerator;
    /** ③ 预评审需要需求实体（取编号/标题/正文）。 */
    private final com.bank.aird.repository.RequirementRepository requirementRepository;
    /**
     * ③ 预评审的读侧：刷新页面后仍能看到上次意见。
     *
     * <p>只从留痕读，不新建结果表——留痕里已经有评分/结论/解析级别/针对哪一版，
     * 再建一张就是第二个真相源。</p>
     */
    private final com.bank.aird.ai.SpecPreReviewReader specPreReviewReader;

    public SpecDocService(SpecDocumentRepository specDocumentRepository,
                          TemplateRepository templateRepository, MockAiService mockAiService,
                          HtmlSanitizerService sanitizer,
                          com.bank.aird.ai.AiGateway aiGateway,
                          com.bank.aird.ai.AiArtifactSignature aiArtifactSignature,
                          com.bank.aird.repository.RequirementRepository requirementRepository,
                          com.bank.aird.ai.SpecPreReviewReader specPreReviewReader,
                          IdGenerator idGenerator) {
        this.specDocumentRepository = specDocumentRepository;
        this.templateRepository = templateRepository;
        this.mockAiService = mockAiService;
        this.sanitizer = sanitizer;
        this.aiGateway = aiGateway;
        this.aiArtifactSignature = aiArtifactSignature;
        this.requirementRepository = requirementRepository;
        this.specPreReviewReader = specPreReviewReader;
        this.idGenerator = idGenerator;
    }

    /** AI 生成需规（新版本）。 */
    @Transactional
    public SpecDocument generate(Requirement requirement) {
        return generate(requirement, null);
    }

    /**
     * AI 生成需规（带生成上下文）：正文按打回意见追加「本次修订说明」章节，版本 +1，
     * 并回写 {@code generation_task_id}（产物 ↔ 生成任务 ↔ 打回记录 可互查）。
     *
     * <p><b>v1.2</b>：改走 {@code AiGateway} 门面 —— Mock 模式委托 {@code MockAiService}（行为逐字不变），
     * 真实模式按 {@code SPEC_GENERATE} 阶段的默认 Skill 装配 prompt 并真实调用。
     * 产出落 {@code ai_mode} 与 {@code skill_run_id}，供前端签名条与留痕对照。</p>
     */
    @Transactional
    public SpecDocument generate(Requirement requirement, GenerationContext ctx) {
        com.bank.aird.ai.AiCallContext aiCtx = new com.bank.aird.ai.AiCallContext(
                com.bank.aird.enums.SkillStageEnum.SPEC_GENERATE,
                com.bank.aird.enums.MergedStageEnum.SPEC_GENERATE,
                requirement.getId(),
                ctx == null ? null : ctx.reason(),
                ctx == null ? 0 : ctx.rejectSeq(),
                ctx == null ? null : ctx.generationTaskId());
        com.bank.aird.ai.AiResult<String> result = aiGateway.specMarkdown(aiCtx, requirement);
        String markdown = result.value();
        int nextVersion = specDocumentRepository.findTopByRequirementIdOrderByVersionDesc(requirement.getId())
                .map(d -> d.getVersion() + 1).orElse(1);
        SpecDocument doc = new SpecDocument();
        doc.setId(idGenerator.nextId());
        doc.setRequirementId(requirement.getId());
        doc.setTemplateId(templateRepository.findByTypeAndDefaultFlagTrue(TemplateType.SRS)
                .map(Template::getId).orElse(null));
        doc.setContentMarkdown(markdown);
        doc.setContentHtml(markdownToHtml(markdown));
        doc.setVersion(nextVersion);
        doc.setStatus(DocStatus.GENERATED);
        doc.setGenerationTaskId(ctx == null ? null : ctx.generationTaskId());
        doc.setCreatedAt(Instant.now());
        doc.setUpdatedAt(Instant.now());
        // v1.2：产物来源标记（历史行默认 MOCK，是真话）
        doc.setAiMode(result.meta() == null || result.meta().mode() == null
                ? "MOCK" : result.meta().mode().name());
        doc.setSkillRunId(result.meta() == null ? null : result.meta().runId());
        return specDocumentRepository.save(doc);
    }

    public SpecDocument latestOf(Long requirementId) {
        return specDocumentRepository.findTopByRequirementIdOrderByVersionDesc(requirementId)
                .orElseThrow(() -> BusinessException.notFound("该需求暂无需规文档"));
    }

    /**
     * ③ 需规预评审（v1.2）：AI 出预评审意见，<b>人工保留最终拍板权</b>。
     *
     * <p>只读：不推进状态机、不改需规正文。返回 {@code aiMode} / {@code signature} 与评审结论，
     * 前端据此显示「这是个建议，最终由你拍板」。真实模式下模型不可用会抛 503，不伪造意见。</p>
     */
    public Map<String, Object> preReview(Long requirementId, SpecDocument doc) {
        Requirement requirement = requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        com.bank.aird.ai.AiCallContext aiCtx = com.bank.aird.ai.AiCallContext.of(
                com.bank.aird.enums.SkillStageEnum.SPEC_REVIEW,
                com.bank.aird.enums.MergedStageEnum.SPEC_REVIEW, requirementId);
        com.bank.aird.ai.AiResult<com.bank.aird.ai.model.SpecReviewDraft> result =
                aiGateway.specReview(aiCtx, requirement, doc);

        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("requirementId", requirementId);
        vo.put("specVersion", doc.getVersion());
        vo.put("aiMode", result.meta() == null || result.meta().mode() == null
                ? "MOCK" : result.meta().mode().name());
        // 状态位与取值同一笔出去：只给 parseLevel 的话，前端拿到 null 还是分不清
        // 「不适用」和「不知道」。这两个 state 是那个区分的唯一载体。
        // 顺序不能倒：confirmStateOf 的第二个参数就是「怎么区分不适用与不知道」的依据，
        // 所以先算出 parseLevelState，再拿它去推 needsHumanConfirmState。
        String parseLevelState = com.bank.aird.ai.AiThreeState.parseStateOfSuccess(result.parseLevel());
        vo.put("needsHumanConfirm", result.needsHumanConfirm());
        vo.put("needsHumanConfirmState", com.bank.aird.ai.AiThreeState
                .confirmStateOf(result.needsHumanConfirm(), parseLevelState));
        vo.put("parseLevel", result.parseLevel());
        vo.put("parseLevelState", parseLevelState);
        vo.put("finalDecisionBy", "HUMAN");   // 明确：AI 只出建议，拍板权在人
        com.bank.aird.ai.model.SpecReviewDraft draft = result.value();
        if (draft != null) {
            vo.put("score", draft.score());
            vo.put("decision", draft.decision());
            vo.put("issues", draft.issues());
            vo.put("suggestions", draft.suggestions());
            vo.put("summary", draft.summary());
        }
        vo.put("signature", aiArtifactSignature.of(
                result.meta() == null || result.meta().mode() == null ? "MOCK" : result.meta().mode().name(),
                result.meta() == null ? null : result.meta().runId(),
                Instant.now()));
        return vo;
    }

    /**
     * 在线编辑保存（不校验版本，向后兼容旧调用方）。
     *
     * <p>等价于 {@code saveContent(requirementId, html, editorId, null)}。</p>
     */
    @Transactional
    public SpecDocument saveContent(Long requirementId, String html, Long editorId) {
        return saveContent(requirementId, html, editorId, null);
    }

    /**
     * 在线编辑保存（HTML 清洗 + Markdown 同步简化处理），带**乐观锁版本校验**。
     *
     * <p>背景（缺陷 P1-1）：AI 重新生成需规会写出新版本（v1 → v2），若前端仍拿着旧版正文
     * 保存，会**静默覆盖**新版本内容。因此保存时允许调用方带上「我正在编辑的版本」，与库中
     * 最新版不一致时返回 409，由前端刷新后重试，避免数据被旧内容覆盖。</p>
     *
     * @param requirementId   需求 id
     * @param html            编辑器正文（入库前经 XSS 白名单清洗）
     * @param editorId        编辑人 id
     * @param expectedVersion 调用方认为的当前版本号；{@code null} 表示跳过校验（旧行为，向后兼容）
     * @return 保存后的需规文档
     * @throws BusinessException 409：{@code expectedVersion} 与库中最新版不一致
     */
    @Transactional
    public SpecDocument saveContent(Long requirementId, String html, Long editorId, Integer expectedVersion) {
        SpecDocument doc = latestOf(requirementId);
        if (expectedVersion != null && !expectedVersion.equals(doc.getVersion())) {
            throw BusinessException.conflict("需规已更新到 v" + doc.getVersion()
                    + "，你正在编辑的是 v" + expectedVersion + "，请刷新后重试");
        }
        doc.setContentHtml(sanitizer.sanitize(html));
        doc.setContentMarkdown(htmlToMarkdown(doc.getContentHtml()));
        doc.setStatus(DocStatus.EDITING);
        doc.setLastEditedBy(editorId);
        doc.setUpdatedAt(Instant.now());
        return specDocumentRepository.save(doc);
    }

    /** 导出决策：有默认模板 → docx；无模板 → Markdown。 */
    public String exportDecision(Long requirementId) {
        return templateRepository.findByTypeAndDefaultFlagTrue(TemplateType.SRS)
                .filter(t -> t.getFilePath() != null && t.getFilePath().endsWith(".docx"))
                .isPresent() ? "docx" : "markdown";
    }

    public Map<String, Object> toVO(SpecDocument doc) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", doc.getId());
        vo.put("requirementId", doc.getRequirementId());
        vo.put("version", doc.getVersion());
        vo.put("contentHtml", doc.getContentHtml());
        vo.put("contentMarkdown", doc.getContentMarkdown());
        vo.put("status", doc.getStatus());
        vo.put("generationTaskId", doc.getGenerationTaskId());
        vo.put("exportType", exportDecision(doc.getRequirementId()));
        vo.put("updatedAt", doc.getUpdatedAt());
        // v1.2：产物签名（前端签名条一次拿到，避免 N+1）
        vo.put("aiMode", doc.getAiMode() == null ? "MOCK" : doc.getAiMode());
        vo.put("signature", aiArtifactSignature.of(doc.getAiMode(), doc.getSkillRunId(), doc.getCreatedAt()));
        // ③ 预评审意见：按**本文档这一版**去留痕里取，取不到就是 null（键始终存在）。
        //
        // 这一行修的是「刷新即空态」：预评审真跑过、留痕也在，但读侧不返回它，
        // 用户刷新后看到的是空白块——**空白会被读成「没评过」**，于是再点一次，
        // 又花一次真实模型调用。
        //
        // 传 doc.getVersion() 而不是「最近一条」：意见是针对某一版需规的，
        // 拿 v1 的意见配 v2 的正文，界面看起来完全正常，但评的不是眼前这份。
        vo.put("preReview", specPreReviewReader.latest(doc.getRequirementId(), doc.getVersion()));
        return vo;
    }

    /** 极简 Markdown → HTML（支持标题/列表/表格基础结构）。 */
    public String markdownToHtml(String md) {
        if (md == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        boolean inList = false;
        for (String line : md.split("\n")) {
            String t = line.trim();
            if (t.startsWith("### ")) {
                sb.append(closeList(inList)).append("<h3>").append(escape(t.substring(4))).append("</h3>");
                inList = false;
            } else if (t.startsWith("## ")) {
                sb.append(closeList(inList)).append("<h2>").append(escape(t.substring(3))).append("</h2>");
                inList = false;
            } else if (t.startsWith("# ")) {
                sb.append(closeList(inList)).append("<h1>").append(escape(t.substring(2))).append("</h1>");
                inList = false;
            } else if (t.startsWith("- ") || t.matches("^\\d+\\. .*")) {
                if (!inList) {
                    sb.append("<ul>");
                    inList = true;
                }
                sb.append("<li>").append(escape(t.replaceFirst("^(- |\\d+\\. )", ""))).append("</li>");
            } else if (t.isEmpty()) {
                sb.append(closeList(inList));
                inList = false;
            } else {
                sb.append(closeList(inList)).append("<p>").append(escape(t)).append("</p>");
                inList = false;
            }
        }
        sb.append(closeList(inList));
        return sb.toString();
    }

    private String closeList(boolean inList) {
        return inList ? "</ul>" : "";
    }

    /** HTML → Markdown（简化：剥标签、标题还原）。 */
    public String htmlToMarkdown(String html) {
        if (html == null) {
            return "";
        }
        return org.jsoup.Jsoup.parse(html).wholeText();
    }

    private String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
