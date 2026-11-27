package com.bank.aird.repository.insights;

import com.bank.aird.enums.RequirementStatus;

import java.time.Instant;

/**
 * 需求投影行（Q-REQ）。
 *
 * <p><b>为什么是 record 投影而不是实体</b>：{@code requirement} 表含 {@code content_text LONGTEXT}
 * （{@code V1}），select 实体会把正文一起拖进堆；看板只需要 7 个标量列。
 * 详见 {@code InsightsRowLoader} 类注释与设计 §1.2。</p>
 *
 * <p><b>字段顺序 = {@code select new} 的参数顺序，改一个就必须改另一个</b>。
 * 构造器表达式的参数顺序错位时编译器完全无感，只在运行时抛 {@code QueryException}；
 * 若退回 {@code Object[]} 手工映射，错位连异常都没有——那是最难发现的一类错。
 * {@code InsightsRowLoaderTest} 对每条查询都断言了列语义。</p>
 *
 * @param id        需求 ID
 * @param code      需求编号（如 R-2026-001）
 * @param title     需求标题
 * @param status    需求状态（M3 在办判定读 {@code isTerminal()}）
 * @param archived  是否归档
 * @param planId    所属计划 ID（一区/二区/三区的计划筛选靠它，未排计划时可为 null）
 * @param createdAt 创建时间（M1 新建数、M4 平均周期的起点）
 */
public record ReqRow(
        Long id,
        String code,
        String title,
        RequirementStatus status,
        Boolean archived,
        Long planId,
        Instant createdAt) {
}
