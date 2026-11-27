package com.bank.aird.repository.insights;

import com.bank.aird.enums.ClaimStatus;

import java.time.Instant;

/**
 * 认领任务投影行（Q-CLAIM）—— 四区 M18/M19 与巡检 P1/P7。
 *
 * <p><b>为什么按 {@code claimStatus is not null} 过滤而不是按"最近时间"</b>：
 * 认领是<b>状态机</b>（{@code WAIT_APPROVE} / {@code CLAIMED} / {@code CLAIM_EXCEPTION} /
 * {@code REWAIT}…）。"已等待最久"（M19）与"未认领超时"（P1）都只看当前状态，
 * 不看操作时间——否则一个刚刚被 REWAIT 重置过的任务会从清单里消失，
 * 而它恰恰是最该被看见的那个。</p>
 *
 * <p><b>已知偏差（写进 {@code MetricMetaVO.biasNote}，不在本轮修）</b>：
 * {@code CodeGenClaimService.java:248} 在 REWAIT 时把 {@code approve_waiting_since}
 * 重置为 now，于是"异常发生前已经等的那一段"被抹掉 → M18 平均等待<b>偏短</b>。
 * 修它要加 {@code first_waiting_since} 列并改写入路径（N4 禁区）。</p>
 *
 * @param id                  编码任务 ID（P7/M19 展示用）
 * @param requirementId       需求 ID
 * @param claimStatus         认领子态
 * @param approveWaitingSince 开始等待 approve 的时刻（M18 起点 / M19、P1 的等待时长基准）
 * @param approvedAt          approve 完成时刻（M18 终点；未 approve 时 null）
 * @param leaderId            牵头人（P1 的"该谁处理"、P7 的告警对象）
 * @param mrUrl               MR 链接（M19 清单里可点）
 */
public record ClaimRow(
        Long id,
        Long requirementId,
        ClaimStatus claimStatus,
        Instant approveWaitingSince,
        Instant approvedAt,
        Long leaderId,
        String mrUrl) {
}
