package com.bank.aird.repository.insights;

import com.bank.aird.enums.EscalationLevel;
import com.bank.aird.enums.StageAction;

import java.time.Instant;

/**
 * 卡点留痕投影行（Q-APPR-WIN / Q-APPR-REJ / P5 的 FORCED_MANUAL 扫描）。
 *
 * <p><b>为什么把 {@code id} 也投影出来</b>：{@code operateTime} 来自 {@code Instant.now()}，
 * Windows 时钟粒度约 1ms —— 同一毫秒内多次确认会得到<b>完全相同的 operateTime</b>
 * （{@code StageApprovalRepository.java:20-24} 记的实测事故：全量 8 次里红 3 次）。
 * M6 要取"每个需求每阶段最早的那条 APPROVE"，同毫秒时必须用雪花 id 兜底把"最早"钉死，
 * 否则同一份数据两次刷新会挑到不同行，一次通过率随机跳。</p>
 *
 * <p><b>Q-APPR-REJ 的两个 null</b>：那条查询不需要 {@code escalationLevel} / {@code respondedAt}，
 * 传 {@code null, null}。若 Hibernate 对 null 字面量做不了类型推断，
 * 会在 {@code findRejectRows} 的注释里写明退化方式。</p>
 *
 * @param requirementId   需求 ID
 * @param stage           阶段名（{@code RequirementStatus} 名，如 {@code TEST_REPORT}）
 * @param action          动作（APPROVE / REJECT / SUBMIT / ROLLBACK）
 * @param operateTime     操作时间
 * @param id              留痕主键（雪花，单调递增；同毫秒排序的兜底键）
 * @param escalationLevel 连续打回升级级别快照（可空）
 * @param respondedAt     人工响应时间（P5 判 {@code null} = 未响应）
 */
public record ApprRow(
        Long requirementId,
        String stage,
        StageAction action,
        Instant operateTime,
        Long id,
        EscalationLevel escalationLevel,
        Instant respondedAt) {
}
