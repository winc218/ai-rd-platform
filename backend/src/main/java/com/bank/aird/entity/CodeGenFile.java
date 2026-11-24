package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 一次生成任务的产物文件（V42，路径C 形态1 的前置）。
 *
 * <p><b>为什么要落库</b>：产物原来是内存里的 {@code FileBlob}，push 完就没了。路径C 的
 * 「导出补丁包」需要内容<b>成为库里的事实</b>——否则导出功能写出来也无米下锅。</p>
 *
 * <p><b>同一 task + path 只有一行</b>（唯一约束），写入即整任务替换：重试/重新生成表达的是
 * "这一版产物"，追加会让导出包同时带上两份同名文件，而人只会看到最后被 apply 进去的那份。</p>
 */
@Data
@Entity
@Table(name = "code_gen_file")
public class CodeGenFile {

    @Id
    private Long id;

    @Column(name = "task_id", nullable = false)
    private Long taskId;

    /** 仓库内相对路径（如 {@code src/main/java/a/A.java}）。 */
    @Column(name = "file_path", nullable = false, length = 512)
    private String filePath;

    /**
     * 文件完整内容（UTF-8 文本）。
     *
     * <p>可空：删除项没有内容；{@code BINARY_UNSUPPORTED} 的文件平台明确不保存内容。</p>
     */
    @Lob
    @Column(name = "content")
    private String content;

    /** 内容的 SHA-256（十六进制小写）；无内容时为 null。 */
    @Column(name = "sha256", length = 64)
    private String sha256;

    /**
     * 变化提示：{@code create} / {@code update} / {@code delete}（与 {@code CommitFileActions} 同一套词），
     * 或 {@code BINARY_UNSUPPORTED}（产物像二进制，平台拒绝保存内容）。
     */
    @Column(name = "change_hint", nullable = false, length = 24)
    private String changeHint;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    /** 该行的内容是否可用（导出/对账时先看它，避免把"没有内容"当成"空文件"）。 */
    public boolean hasContent() {
        return content != null && !"BINARY_UNSUPPORTED".equals(changeHint);
    }
}
