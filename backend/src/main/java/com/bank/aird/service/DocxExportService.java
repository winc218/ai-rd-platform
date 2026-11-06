package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.StorageService;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SpecDocument;
import com.bank.aird.entity.Template;
import com.bank.aird.enums.TemplateType;
import com.bank.aird.repository.TemplateRepository;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * docx 导出服务（POI XWPF）：
 * ① 有模板 → 占位符填充（先合并 run 再替换，覆盖正文/表格/页眉页脚）；
 * ② 无模板 → HTML→docx 语义转换（h1-h4/p/li/table，样式降级）。
 */
@Service
public class DocxExportService {

    private final TemplateRepository templateRepository;
    private final StorageService storageService;

    public DocxExportService(TemplateRepository templateRepository, StorageService storageService) {
        this.templateRepository = templateRepository;
        this.storageService = storageService;
    }

    /** 需规导出：有默认 docx 模板 → 占位符填充；否则 → HTML 直转 docx。 */
    public byte[] exportSpecDocx(Requirement requirement, SpecDocument doc) {
        Template template = templateRepository.findByTypeAndDefaultFlagTrue(TemplateType.SRS)
                .filter(t -> t.getFilePath() != null && t.getFilePath().endsWith(".docx"))
                .orElse(null);
        if (template != null) {
            byte[] templateBytes = storageService.load(template.getFilePath());
            Map<String, String> values = new HashMap<>();
            values.put("title", requirement.getTitle());
            values.put("code", requirement.getCode());
            values.put("content", Jsoup.parse(doc.getContentHtml() == null ? "" : doc.getContentHtml()).text());
            values.put("background", "本需求将对业务现状进行优化，打通线上线下环节。");
            values.put("objective", "提升流程效率与客户体验。");
            return fillPlaceholders(templateBytes, values);
        }
        return htmlToDocx(doc.getContentHtml() == null ? "" : doc.getContentHtml(), requirement.getTitle());
    }

    /** 占位符填充关键坑点：Word 会把 ${key} 拆成多个 run，必须先合并段落文本再替换。 */
    public byte[] fillPlaceholders(byte[] templateBytes, Map<String, String> values) {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(templateBytes));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            // 正文段落
            for (XWPFParagraph p : doc.getParagraphs()) {
                replaceInParagraph(p, values);
            }
            // 表格
            for (XWPFTable table : doc.getTables()) {
                table.getRows().forEach(row -> row.getTableCells()
                        .forEach(cell -> cell.getParagraphs().forEach(p -> replaceInParagraph(p, values))));
            }
            // 页眉页脚
            doc.getHeaderList().forEach(h -> h.getParagraphs().forEach(p -> replaceInParagraph(p, values)));
            doc.getFooterList().forEach(f -> f.getParagraphs().forEach(p -> replaceInParagraph(p, values)));
            doc.write(out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new BusinessException(500, "docx 模板占位符填充失败：" + e.getMessage());
        }
    }

    private void replaceInParagraph(XWPFParagraph paragraph, Map<String, String> values) {
        String text = paragraph.getText();
        if (text == null || !text.contains("${")) {
            return;
        }
        String replaced = text;
        for (Map.Entry<String, String> entry : values.entrySet()) {
            replaced = replaced.replace("${" + entry.getKey() + "}", entry.getValue());
        }
        if (replaced.equals(text)) {
            return;
        }
        // 合并 run：保留首个 run 样式，清空其余
        List<XWPFRun> runs = paragraph.getRuns();
        if (runs.isEmpty()) {
            return;
        }
        runs.get(0).setText(replaced, 0);
        for (int i = runs.size() - 1; i >= 1; i--) {
            paragraph.removeRun(i);
        }
    }

    /** HTML → docx（jsoup 解析，语义保真、样式降级）。 */
    public byte[] htmlToDocx(String html, String title) {
        try (XWPFDocument doc = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Element body = Jsoup.parse(html).body();
            for (Element el : body.children()) {
                switch (el.tagName()) {
                    case "h1", "h2", "h3", "h4" -> {
                        XWPFParagraph p = doc.createParagraph();
                        p.setStyle("Heading" + el.tagName().substring(1));
                        p.createRun().setText(el.text());
                    }
                    case "ul", "ol" -> {
                        for (Element li : el.children()) {
                            XWPFParagraph p = doc.createParagraph();
                            p.createRun().setText("• " + li.text());
                        }
                    }
                    case "table" -> {
                        XWPFTable table = doc.createTable();
                        table.getRow(0).getCell(0).setText("内容");
                        table.getRow(0).addNewTableCell().setText("说明");
                        for (Element tr : el.select("tr")) {
                            XWPFTableCell[] cells = table.createRow().getTableCells()
                                    .toArray(new XWPFTableCell[0]);
                            List<Element> tds = tr.select("th,td");
                            for (int i = 0; i < Math.min(cells.length, tds.size()); i++) {
                                cells[i].setText(tds.get(i).text());
                            }
                        }
                    }
                    default -> {
                        if (!el.text().isBlank()) {
                            doc.createParagraph().createRun().setText(el.text());
                        }
                    }
                }
            }
            doc.write(out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new BusinessException(500, "HTML 转 docx 失败：" + e.getMessage());
        }
    }
}
