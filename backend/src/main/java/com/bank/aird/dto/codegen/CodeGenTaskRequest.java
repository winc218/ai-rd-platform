package com.bank.aird.dto.codegen;

import com.bank.aird.enums.CodeGenMode;

import java.util.List;

/**
 * 创建代码生成任务请求（对齐 07 §9.5 接口 31）。
 *
 * @param requirementId 需求 id
 * @param mode          PLATFORM（模式A）/ LOCAL（模式B）
 * @param repoIds       目标仓库（可空：空则由 ReqRepoLink 解析）
 */
public record CodeGenTaskRequest(Long requirementId, CodeGenMode mode, List<Long> repoIds) {
}
