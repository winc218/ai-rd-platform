package com.bank.aird.dto.codegen;

import java.util.List;

/**
 * 任务详情页「评审意见」面板的分页视图（P0-3 读接口）。
 *
 * <p><b>为什么按 {@code diffNotes} / {@code overallNotes} 分成两组返回，而不是一组加个 type 字段</b>：
 * 页面就是两组分开展示的（行内意见要显示"文件:行号"，整体评论没有行号可显示）。
 * 若只返一组，前端必须自己按 {@code noteType} 过滤——两处过滤就是两处口径，
 * 一旦某个 note 的 type 出现第三种值，它会在两边都消失（既不在 diff 组也不在 overall 组），
 * 这恰恰是 AC7 要防的"被丢弃"。服务端分组，语义只有一处。</p>
 *
 * <p><b>{@code total} 与 {@code resolvedCount} 是"整个 MR"的口径，不是当前页</b>：
 * 面板要恒定显示「GitLab 侧标记：已解决 N / 总 M」，M 若是本页条数，翻页后数字就变，
 * 用户会以为意见凭空增减。</p>
 *
 * @param mrIid         MR iid（字符串：与 {@code code_gen_task.mr_iid} 同口径，避免前导零/脏值差异）
 * @param total         该 MR 已镜像的意见总数
 * @param resolvedCount 其中 GitLab 侧标记 resolved=true 的条数
 * @param lastSyncedAt  最近一次写入时间（全体行 updated_at 的最大值），null = 从未同步
 * @param lastSource    最近一次写入的来源
 * @param diffNotes     行内意见（当前页）
 * @param overallNotes  整体评论（当前页）
 * @param page          当前页（从 1 开始）
 * @param size          每页条数
 */
public record MrReviewNotePageVO(String mrIid, long total, long resolvedCount, String lastSyncedAt,
                                String lastSource, List<MrReviewNoteVO> diffNotes,
                                List<MrReviewNoteVO> overallNotes, int page, int size) {
}
