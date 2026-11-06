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
    private final IdGenerator idGenerator;

    public SpecDocService(SpecDocumentRepository specDocumentRepository,
                          TemplateRepository templateRepository, MockAiService mockAiService,
                          HtmlSanitizerService sanitizer, IdGenerator idGenerator) {
        this.specDocumentRepository = specDocumentRepository;
        this.templateRepository = templateRepository;
        this.mockAiService = mockAiService;
        this.sanitizer = sanitizer;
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
     */
    @Transactional
    public SpecDocument generate(Requirement requirement, GenerationContext ctx) {
        String markdown = mockAiService.generateSpecMarkdown(requirement, ctx);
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
        return specDocumentRepository.save(doc);
    }

    public SpecDocument latestOf(Long requirementId) {
        return specDocumentRepository.findTopByRequirementIdOrderByVersionDesc(requirementId)
                .orElseThrow(() -> BusinessException.notFound("该需求暂无需规文档"));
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
