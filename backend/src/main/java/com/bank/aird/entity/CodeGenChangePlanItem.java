package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

/**
 * 改动计划里的一行 = 模型认为要改的一个文件（P0-1，V47）。
 *
 * <h3>为什么一行一个文件，而不是把清单塞成计划行上的一个 JSON 列</h3>
 * <p>勾选状态必须能落到"某一个文件"上。塞成 JSON，勾选就是"读全文 → 改一个字段 → 写回全文"，
 * 两个人同时勾不同文件时必丢更新——而丢的那一下表现为"我明明取消了它，还是被改了"。</p>
 *
 * <h3>{@code intent} 可空且不许编</h3>
 * <p>意图是模型给的。模型没给就存 null，页面显示"未说明"。
 * <b>不许用路径反推一句看起来像意图的话</b>（例如把 {@code UserService.java} 反推成"用户服务"）：
 * 那句话出自平台而不是模型，人却会当成模型的分析结果。</p>
 */
@Data
@Entity
@Table(name = "code_gen_plan_item")
public class CodeGenChangePlanItem {

    @Id
    private Long id;

    @Column(name = "plan_id", nullable = false)
    private Long planId;

    /** 仓库内相对路径（与 {@code code_gen_file.file_path} 同一套口径）。 */
    @Column(name = "file_path", nullable = false, length = 512)
    private String filePath;

    /** 一句话意图；模型没给就是 null（不编）。 */
    @Column(name = "intent", length = 500)
    private String intent;

    /** 所属故事；模型给了但不在本需求下 → 整批拒绝（设计 §3.4）。 */
    @Column(name = "story_id")
    private Long storyId;

    /** {@code create} / {@code update} / {@code delete}（与 {@code code_gen_file.change_hint} 同一套词）。 */
    @Column(name = "change_type", length = 16)
    private String changeType;

    /**
     * 人是否保留了这个文件。
     *
     * <p>注意：<b>生成不读这一列</b>，生成读计划行上的 {@code keep_paths_json} 快照。
     * 这一列只服务界面回显与审计（"他勾掉了哪几个"）。</p>
     */
    @Column(name = "kept", nullable = false)
    private Boolean kept = Boolean.TRUE;
}
