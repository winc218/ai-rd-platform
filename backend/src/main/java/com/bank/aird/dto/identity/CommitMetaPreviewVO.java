package com.bank.aird.dto.identity;

import java.util.List;

/**
 * commit message 元数据（Trailer 段）预览（对齐 07 §17 / §21.3 接口 53 / PRD §4L.2）。
 *
 * @param taskId         代码生成任务
 * @param requirementCode 需求编号（{@code REQ-{planCode}-{seq}}）
 * @param mode           生成来源（PLATFORM / LOCAL）
 * @param trailers       8 字段 Trailer 列表（顺序与 §17.1 一致）
 * @param messagePreview 完整 commit message 预览
 */
public record CommitMetaPreviewVO(
        Long taskId,
        String requirementCode,
        String mode,
        List<String> trailers,
        String messagePreview) {
}
