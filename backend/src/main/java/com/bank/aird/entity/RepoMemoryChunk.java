package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 代码片段索引（模块级 + 关键类摘要，对齐 07 §2.2.4）。
 *
 * <p>向量本体存 OBS，库中只存 {@code vectorRef} 引用；KEYWORD 模式为空。</p>
 */
@Data
@Entity
@Table(name = "repo_memory_chunk")
public class RepoMemoryChunk {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long indexId;

    @Column(nullable = false)
    private Long repoId;

    /** 模块路径（推测定位的锚点）。 */
    @Column(length = 512)
    private String modulePath;

    @Column(length = 1024)
    private String filePath;

    /** CLASS / METHOD / CONFIG / SQL / API。 */
    @Column(length = 32)
    private String chunkType;

    /** 类/方法/接口名。 */
    @Column(length = 256)
    private String symbolName;

    /** 摘要（关键类/方法的自然语言摘要）。 */
    @Column(length = 2048)
    private String summary;

    /** 向量在 OBS 中的引用（KEYWORD 模式为空）。 */
    @Column(length = 512)
    private String vectorRef;

    /** 关键词（降级检索用）。 */
    @Column(length = 1024)
    private String keywords;

    /** 内容哈希（增量 diff 判断是否需重嵌入）。 */
    @Column(length = 64)
    private String contentHash;

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
