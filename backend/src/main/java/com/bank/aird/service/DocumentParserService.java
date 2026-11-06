package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 需求文档解析服务：docx（POI）/ pdf（pdfbox）/ md、txt 直接读取。
 */
@Service
public class DocumentParserService {

    public String extractText(String filename, byte[] bytes) {
        String ext = extension(filename);
        return switch (ext) {
            case "docx" -> extractDocx(bytes);
            case "pdf" -> extractPdf(bytes);
            case "md", "markdown", "txt" -> new String(bytes, StandardCharsets.UTF_8);
            default -> throw new BusinessException(400,
                    "不支持的文件类型：." + ext + "（支持 .docx / .pdf / .md / .txt）");
        };
    }

    private String extractDocx(byte[] bytes) {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes));
             XWPFWordExtractor extractor = new XWPFWordExtractor(doc)) {
            return extractor.getText() == null ? "" : extractor.getText().trim();
        } catch (Exception e) {
            throw new BusinessException(400, "Word 文件解析失败：" + e.getMessage());
        }
    }

    private String extractPdf(byte[] bytes) {
        try (PDDocument doc = PDDocument.load(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            return stripper.getText(doc) == null ? "" : stripper.getText(doc).trim();
        } catch (IOException e) {
            throw new BusinessException(400, "PDF 文件解析失败：" + e.getMessage());
        }
    }

    private String extension(String filename) {
        if (filename == null || !filename.contains(".")) {
            return "";
        }
        return filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }
}
