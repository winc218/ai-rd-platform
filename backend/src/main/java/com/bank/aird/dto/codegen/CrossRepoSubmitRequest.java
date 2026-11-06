package com.bank.aird.dto.codegen;

import com.bank.aird.enums.CodeGenMode;

import java.util.List;

/**
 * 跨仓库统一提交请求（对齐 07 §9.6 接口 43 / §8.2）。
 *
 * @param requirementId 需求 id
 * @param repoIds       涉及的仓库（可空：空则由 {@code ReqRepoLink} 解析）
 * @param mode          生成模式（{@code PLATFORM} 模式A / {@code LOCAL} 模式B；可空默认 {@code PLATFORM}）
 * @param strategy      可选：需求级放行策略覆盖（{@code STRICT}/{@code INDEPENDENT}；空则用系统默认，PRD §4N.1）
 */
public record CrossRepoSubmitRequest(
        Long requirementId,
        List<Long> repoIds,
        CodeGenMode mode,
        String strategy) {
}
