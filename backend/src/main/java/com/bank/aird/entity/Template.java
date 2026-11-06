package com.bank.aird.entity;

import com.bank.aird.enums.TemplateType;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 文档模板（两类分页签：需求说明书模板 / 需求规格说明书模板；docx 占位符 ${key}）。
 */
@Data
@Entity
@Table(name = "template")
public class Template {
    @Id
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private TemplateType type;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(length = 512)
    private String filePath;

    /** 模板内占位符变量字典（JSON 数组）。 */
    @Column(columnDefinition = "TEXT")
    private String placeholderSchemaJson;

    @Column(nullable = false)
    private Boolean defaultFlag = false;

    @Column(nullable = false)
    private Boolean active = true;

    private Long uploadedBy;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();
}
