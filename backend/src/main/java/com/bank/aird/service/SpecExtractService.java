package com.bank.aird.service;

import com.bank.aird.entity.SpecDocument;
import com.bank.aird.repository.SpecDocumentRepository;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 需规结构化提取服务：从 SpecDocument 提取「功能描述/用户范围及权限/功能界面描述」
 * （Excel 导出 9 列的第 2~4 列来源；结构化优先、jsoup 解析兜底；图片→占位符）。
 */
@Service
public class SpecExtractService {

    private final SpecDocumentRepository specDocumentRepository;

    public SpecExtractService(SpecDocumentRepository specDocumentRepository) {
        this.specDocumentRepository = specDocumentRepository;
    }

    /**
     * 提取三列（需求级粒度；特性/故事复用同一需求片段）。
     *
     * @return {functionalDesc, userScope, uiDesc}
     */
    public Map<String, String> extract(Long requirementId) {
        Map<String, String> result = new LinkedHashMap<>();
        result.put("functionalDesc", "（需规未生成/未解析）");
        result.put("userScope", "（需规未生成/未解析）");
        result.put("uiDesc", "（需规未生成/未解析）");
        SpecDocument doc = specDocumentRepository
                .findTopByRequirementIdOrderByVersionDesc(requirementId).orElse(null);
        if (doc == null || doc.getContentHtml() == null) {
            return result;
        }
        Document html = Jsoup.parse(doc.getContentHtml());
        // 图片 → 占位符
        int imgIndex = 1;
        for (Element img : html.select("img")) {
            String alt = img.attr("alt");
            img.replaceWith(new org.jsoup.nodes.TextNode(
                    "[图片：" + (alt == null || alt.isBlank() ? "功能界面示意图" + imgIndex++ : alt) + "]"));
        }
        result.put("functionalDesc", sectionText(html, "功能描述"));
        result.put("userScope", sectionText(html, "用户范围及权限", "用户范围", "权限"));
        result.put("uiDesc", sectionText(html, "功能界面描述", "功能界面"));
        return result;
    }

    /** 按标题关键词定位章节并提取其下文本（直到下一个同级标题）。 */
    private String sectionText(Document html, String... keywords) {
        for (Element heading : html.select("h1,h2,h3,h4")) {
            String title = heading.text();
            for (String keyword : keywords) {
                if (title.contains(keyword)) {
                    StringBuilder sb = new StringBuilder();
                    Element next = heading.nextElementSibling();
                    while (next != null && !next.tagName().matches("h1|h2|h3|h4")) {
                        if (!next.text().isBlank()) {
                            if (sb.length() > 0) {
                                sb.append("；");
                            }
                            sb.append(next.text());
                        }
                        next = next.nextElementSibling();
                    }
                    return sb.length() == 0 ? "（空）" : sb.toString();
                }
            }
        }
        return "（需规未包含该章节）";
    }
}
