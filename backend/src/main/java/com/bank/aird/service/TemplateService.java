package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.StorageService;
import com.bank.aird.entity.Template;
import com.bank.aird.enums.TemplateType;
import com.bank.aird.repository.TemplateRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模板服务：两类分页签（需求说明书模板/需求规格说明书模板）上传、启停、设默认、占位符校验。
 */
@Service
public class TemplateService {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([a-zA-Z][a-zA-Z0-9_]*)}");

    private final TemplateRepository templateRepository;
    private final StorageService storageService;
    private final IdGenerator idGenerator;

    public TemplateService(TemplateRepository templateRepository, StorageService storageService,
                           IdGenerator idGenerator) {
        this.templateRepository = templateRepository;
        this.storageService = storageService;
        this.idGenerator = idGenerator;
    }

    public List<Map<String, Object>> listByType(TemplateType type) {
        return templateRepository.findByType(type).stream().map(t -> {
            Map<String, Object> vo = new LinkedHashMap<String, Object>();
            vo.put("id", t.getId());
            vo.put("type", t.getType());
            vo.put("typeLabel", t.getType().getLabel());
            vo.put("name", t.getName());
            vo.put("filePath", t.getFilePath());
            vo.put("placeholders", t.getPlaceholderSchemaJson());
            vo.put("defaultFlag", t.getDefaultFlag());
            vo.put("active", t.getActive());
            vo.put("createdAt", t.getCreatedAt());
            return vo;
        }).toList();
    }

    /** 上传模板（docx/md；解析占位符 ${key} 字典）。 */
    @Transactional
    public Template upload(TemplateType type, String name, MultipartFile file, Long uploaderId) throws IOException {
        String filename = file.getOriginalFilename();
        if (filename == null || !(filename.endsWith(".docx") || filename.endsWith(".md"))) {
            throw new BusinessException(400, "模板仅支持 .docx / .md 格式");
        }
        byte[] bytes = file.getBytes();
        String objectKey = "templates/" + type.name().toLowerCase() + "/" + idGenerator.nextId() + "-" + filename;
        storageService.store(bytes, objectKey);
        // 占位符提取（md 直接扫文本；docx 扫 XML 文本）
        String text = filename.endsWith(".md")
                ? new String(bytes, java.nio.charset.StandardCharsets.UTF_8)
                : extractDocxText(bytes);
        List<String> placeholders = new java.util.ArrayList<>();
        Matcher matcher = PLACEHOLDER.matcher(text);
        while (matcher.find()) {
            if (!placeholders.contains(matcher.group(1))) {
                placeholders.add(matcher.group(1));
            }
        }
        Template t = new Template();
        t.setId(idGenerator.nextId());
        t.setType(type);
        t.setName(name == null || name.isBlank() ? filename : name);
        t.setFilePath(objectKey);
        t.setPlaceholderSchemaJson(com.bank.aird.common.JsonUtil.toJson(placeholders));
        t.setDefaultFlag(false);
        t.setActive(true);
        t.setUploadedBy(uploaderId);
        t.setCreatedAt(Instant.now());
        return templateRepository.save(t);
    }

    private String extractDocxText(byte[] bytes) {
        try (org.apache.poi.xwpf.usermodel.XWPFDocument doc =
                     new org.apache.poi.xwpf.usermodel.XWPFDocument(new java.io.ByteArrayInputStream(bytes));
             org.apache.poi.xwpf.extractor.XWPFWordExtractor extractor =
                     new org.apache.poi.xwpf.extractor.XWPFWordExtractor(doc)) {
            return extractor.getText() == null ? "" : extractor.getText();
        } catch (Exception e) {
            return "";
        }
    }

    /** 设为默认（同类型唯一默认）。 */
    @Transactional
    public Template setDefault(Long id) {
        Template t = getOrThrow(id);
        for (Template other : templateRepository.findByType(t.getType())) {
            if (!other.getId().equals(id) && Boolean.TRUE.equals(other.getDefaultFlag())) {
                other.setDefaultFlag(false);
                templateRepository.save(other);
            }
        }
        t.setDefaultFlag(true);
        return templateRepository.save(t);
    }

    @Transactional
    public Template setActive(Long id, boolean active) {
        Template t = getOrThrow(id);
        t.setActive(active);
        return templateRepository.save(t);
    }

    @Transactional
    public void delete(Long id) {
        Template t = getOrThrow(id);
        if (Boolean.TRUE.equals(t.getDefaultFlag())) {
            throw BusinessException.conflict("默认模板不可删除，请先设置其他模板为默认");
        }
        if (t.getFilePath() != null) {
            storageService.delete(t.getFilePath());
        }
        templateRepository.delete(t);
    }

    public Template getOrThrow(Long id) {
        return templateRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("模板不存在: " + id));
    }
}
