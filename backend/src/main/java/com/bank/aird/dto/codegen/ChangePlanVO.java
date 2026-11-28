package com.bank.aird.dto.codegen;

import java.time.Instant;
import java.util.List;

/**
 * 改动计划（P0-1）的对外视图。
 *
 * <h3>为什么字段叫 {@code changePlanId} 一系</h3>
 * <p>{@code CodeGenTaskVO.planId} <b>已经是投产计划</b>（值是 {@code requirement.getPlanId()}）。
 * 同一条任务上出现两个 planId，编译不报错，只会在某天有人读日志时把两者搞混。
 * 所以本需求的接口、字段、前端状态一律用 {@code changePlan*}。</p>
 *
 * @param id            计划 id
 * @param taskId        所属任务
 * @param status        {@code PENDING} / {@code CONFIRMED} / {@code ABANDONED}
 * @param items         逐文件明细（按路径排序，界面直接顺序渲染）
 * @param extraDiscarded 生成时被丢弃的越界路径（{@code 、}分隔；未生成时为 null）
 * @param modelName     计划那次调用的模型名（可追原文）
 * @param confirmedBy   谁确认的（未确认为 null）
 * @param confirmedAt   什么时候确认的（未确认为 null）
 */
public record ChangePlanVO(Long id, Long taskId, String status, List<Item> items,
                           String extraDiscarded, String modelName,
                           String confirmedBy, Instant confirmedAt, Instant createdAt) {

    /**
     * 计划里的一行。
     *
     * @param path       仓库内相对路径
     * @param intent     模型给的一句话意图；<b>null 就是"未说明"</b>，界面不许反推
     * @param storyId    所属故事（可空）
     * @param changeType {@code create} / {@code update} / {@code delete}
     * @param kept       人是否保留（确认前的初始值都是 true）
     */
    public record Item(String path, String intent, Long storyId, String changeType, boolean kept) {
    }
}
