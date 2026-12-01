package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * MR 评审意见的<b>只读镜像</b>（P0-3 第一段，V49）。
 *
 * <h3>它是什么、不是什么</h3>
 * <p>一条来自 GitLab MR 的评审意见（行内 diff note 或整体评论）在平台侧的留痕。
 * 平台<b>只镜像</b>：不判定意见是否成立、不回复、不把意见标记为已解决、不改任何代码。
 * 名字里必须带 {@code Mr}——{@link ReviewRecord} 那套是<b>需求评审</b>（AI 可行性评审产出
 * + 人工评审富文本），同名不同物，混用会让 MR 意见出现在需求评审页。</p>
 *
 * <h3>三个时间各自的语义（不许合并，见 V49 迁移注释五）</h3>
 * <ul>
 *   <li>{@link #gitlabCreatedAt} / {@link #gitlabUpdatedAt}：<b>GitLab 侧</b>时间；
 *       后者只作"要不要刷 body"的判据，不参与平台排序。</li>
 *   <li>{@link #fetchedAt}：平台<b>第一次看见它</b>的时刻，此后<b>永不更新</b>。</li>
 *   <li>{@link #createdAt}：本行第一次写入，<b>永不变</b>；{@link #updatedAt}：最后一次写入。</li>
 * </ul>
 *
 * <h3>为什么 {@code id} 没有 {@code @GeneratedValue}</h3>
 * <p>本仓主键一律由应用层 {@code IdGenerator.nextId()} 生成（V47 与全表同口径）。
 * 加自增会与既有「应用层发号」形成两套发号器，跨表引用时看不出该按哪套生成。</p>
 */
@Data
@Entity
@Table(name = "mr_review_note")
public class MrReviewNote {

    /** 行内意见：{@code object_attributes.position} 有非空 new_path / old_path。 */
    public static final String TYPE_DIFF = "DIFF_NOTE";
    /** 整体评论：无 position，或 position 缺 new_path/old_path（缺失/空对象一律降级，不丢弃）。 */
    public static final String TYPE_OVERALL = "OVERALL_NOTE";

    /** 来源：GitLab webhook 自动投递。 */
    public static final String SOURCE_WEBHOOK = "WEBHOOK";
    /** 来源：人在页面上点【同步一次】。 */
    public static final String SOURCE_MANUAL_SYNC = "MANUAL_SYNC";

    @Id
    private Long id;

    /** 平台仓库 id（webhook 的 project.id 经既有映射得到）。 */
    @Column(name = "repo_id", nullable = false)
    private Long repoId;

    /**
     * MR 的 iid（与 {@code CodeGenTask.mrIid}、认领回查同一关联键 {@code (repoId, mrIid)}）。
     *
     * <p><b>不是</b> {@code code_gen_task.id}：webhook 到达时该 MR 可能<b>还没有</b>任务，
     * 意见照样要收（AC5），所以关联不能走 task_id。</p>
     */
    @Column(name = "mr_iid", nullable = false)
    private Integer mrIid;

    /** GitLab note id（幂等键的一半，与 {@code repoId} 一起唯一）。 */
    @Column(name = "gitlab_note_id", nullable = false)
    private Long gitlabNoteId;

    /** GitLab discussion id（可空：不是每个版本都在 note payload 里给）。 */
    @Column(name = "discussion_id", length = 64)
    private String discussionId;

    /** {@link #TYPE_DIFF} / {@link #TYPE_OVERALL}。 */
    @Column(name = "note_type", nullable = false, length = 24)
    private String noteType = TYPE_OVERALL;

    /** {@code position.new_path}（空则 {@code old_path}）；整体评论为 {@code null}。 */
    @Column(name = "file_path", length = 512)
    private String filePath;

    /** {@code position.new_line} → 空则 {@code old_line} → 都空则 {@code null}。 */
    @Column(name = "line_number")
    private Integer lineNumber;

    /** GitLab 账号名（{@code user.username}）。 */
    @Column(name = "author_username", nullable = false, length = 128)
    private String authorUsername;

    /**
     * 作者能否对上平台用户。<b>仅作展示标记</b>，任何地方不得据此授权。
     *
     * <p>依据 {@code users.git_account_ref} 可空且非唯一（V11:357），见 V49 注释六。</p>
     */
    @Column(name = "author_is_platform_user", nullable = false)
    private Boolean authorIsPlatformUser = Boolean.FALSE;

    /** 意见原文，<b>不截断、不改写、不摘要</b>（审计证据）。 */
    @Lob
    @Column(name = "body", nullable = false)
    private String body;

    /**
     * 照抄 GitLab 的 {@code resolved}；{@code null} = <b>不适用</b>（GitLab 没给，例如整体评论）。
     *
     * <p>绝不能把 {@code null} 回填成 {@code false}：那是平台替 GitLab 判定"未解决"，
     * 而评审人从未说过这句话（PRD U2）。</p>
     */
    @Column(name = "resolved")
    private Boolean resolved;

    /** 最近一次写入的来源：{@link #SOURCE_WEBHOOK} / {@link #SOURCE_MANUAL_SYNC}。 */
    @Column(name = "source", nullable = false, length = 16)
    private String source = SOURCE_WEBHOOK;

    @Column(name = "gitlab_created_at", nullable = false)
    private Instant gitlabCreatedAt;

    @Column(name = "gitlab_updated_at", nullable = false)
    private Instant gitlabUpdatedAt;

    /** 平台首次入库时间，<b>此后永不更新</b>。 */
    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** 是否行内意见（带文件与行号）。 */
    public boolean isDiffNote() {
        return TYPE_DIFF.equals(noteType);
    }
}
