package com.bank.aird.dto.codegen;

import com.bank.aird.entity.MrReviewNote;

import java.time.Instant;

/**
 * 一条 MR 评审意见（P0-3 读接口的一行）。
 *
 * <p><b>{@code resolved} 是三态的，序列化后必须保留 null</b>：{@code true}=GitLab 侧已标记解决、
 * {@code false}=GitLab 侧未标记、{@code null}=<b>不适用</b>（整体评论不可解决）。
 * 前端据此显示"已解决/未解决/不适用"，<b>不能</b>把 null 画成"未解决"（PRD U2）。</p>
 *
 * <p><b>没有 {@code repoId}/{@code mrIid} 字段</b>：这两项是查询入参，逐行返回等于把同一个值
 * 重复 N 遍；它们由 {@link MrReviewNotePageVO#mrIid()} 统一给出。</p>
 *
 * @param id                  平台行 id（前端折叠正文时的 key；不是 GitLab note id）
 * @param noteType            {@code DIFF_NOTE} / {@code OVERALL_NOTE}
 * @param filePath            文件路径，整体评论为 null
 * @param lineNumber          行号，整体评论为 null
 * @param authorUsername      GitLab 账号名
 * @param authorIsPlatformUser 作者是否已登记为平台用户（<b>仅展示</b>，不得用于授权）
 * @param body                意见原文（不截断）
 * @param resolved            GitLab 侧解决状态，null = 不适用
 * @param source              最近一次写入来源：{@code WEBHOOK} / {@code MANUAL_SYNC}
 * @param gitlabCreatedAt     GitLab 侧创建时间（ISO-8601）
 */
public record MrReviewNoteVO(Long id, String noteType, String filePath, Integer lineNumber,
                             String authorUsername, boolean authorIsPlatformUser, String body,
                             Boolean resolved, String source, String gitlabCreatedAt) {

    /** 实体 → 视图。{@code authorIsPlatformUser} 恒不为 null（库内 NOT NULL，实体默认 FALSE）。 */
    public static MrReviewNoteVO of(MrReviewNote note) {
        if (note == null) {
            return null;
        }
        return new MrReviewNoteVO(note.getId(), note.getNoteType(), note.getFilePath(), note.getLineNumber(),
                note.getAuthorUsername(), Boolean.TRUE.equals(note.getAuthorIsPlatformUser()),
                note.getBody(), note.getResolved(), note.getSource(), iso(note.getGitlabCreatedAt()));
    }

    /** {@link Instant} → ISO-8601；null 保持 null（不编造时间）。 */
    public static String iso(Instant at) {
        return at == null ? null : at.toString();
    }
}
