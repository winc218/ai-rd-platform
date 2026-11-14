package com.bank.aird.dto.codegen;

import com.bank.aird.enums.CodeGenMode;

import java.util.List;

/**
 * 创建代码生成任务请求（对齐 07 §9.5 接口 31）。
 *
 * @param requirementId  需求 id
 * @param mode           PLATFORM（模式A）/ LOCAL（模式B）
 * @param repoIds        目标仓库（可空：空则由 ReqRepoLink 解析）
 * @param forceStageGate 是否显式跳过 ⑤ 的前置状态门禁。
 *                       默认 {@code null}/{@code false}：需求必须处于「特性故事已确认」、
 *                       「已阻断」、「测试报告待确认」、「已完成」之一，否则 409。
 *                       （这四个来源由 {@code StateMachineService.canTransition} 现算，不写死清单。）
 *                       置 {@code true} 时仍会执行，但「跳过」会落到任务行
 *                       （{@code stageGateBypassed}/{@code stageGateBypassFrom}）与审计。
 *                       <b>这是有代价的开关</b>：绕过的是 ④ 的人工确认，模型会真跑。
 */
public record CodeGenTaskRequest(Long requirementId, CodeGenMode mode, List<Long> repoIds,
                                 Boolean forceStageGate) {
}
