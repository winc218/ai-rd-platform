package com.bank.aird.dto.insights;

import java.util.List;
import java.util.Map;

/**
 * 一条巡检命中项。
 *
 * <p><b>每个字段都在回答一个具体问题</b>：这条是什么（{@code code/type/title}）、
 * 有多久了（{@code waitedMillis/waitedText}）、凭什么被挑出来（{@code thresholdText}）、
 * 该谁处理（{@code targetRoles/targetUserId}）、怎么处理（{@code actionHint/navigateTo}）。
 * 少任何一项，用户都得自己去别处找——那还不如不发这条提醒。</p>
 *
 * @param code              P1..P7
 * @param type              CLAIM_TIMEOUT / REPORT_MISSING / BLOCK_STALL / GATE_STALL /
 *                          ESCALATION_UNRESPONDED / GENERATION_RUNNING_STUCK / CLAIM_EXCEPTION
 * @param title             一句话（含需求编号），文案模板见设计 §5.3
 * @param requirementId     需求 ID；定位不到时为 null
 * @param requirementCode   需求编号；为 null
 * @param requirementTitle  需求标题；为 null
 * @param stage             8 阶段名，用于前端标签；不适用时 null
 * @param waitedMillis      已等待毫秒；无时间锚（如 P2）时 null
 * @param waitedText        服务端算好的等待文案（「3 天 4 小时」/「未收到报告」）
 * @param thresholdText     「阈值 2 天」——让人知道为什么它被挑出来
 * @param targetRoles       该谁处理（{@code RoleEnum} 名）
 * @param targetUserId      能定位到人时给（P1/P7 的 leaderId）
 * @param actionHint        处置提示（「在 GitLab approve；或走既有 claim:remind 催办」）
 * @param navigateTo        站内路径，如 {@code /requirements/123}
 * @param extra             附加信息（P2: noReport/notVerified；P6: generationTaskId/startedAt/stage）
 * @param approximate       true = 进入时刻早于可查范围，waitedMillis 是下界
 */
public record PatrolItemVO(
        String code,
        String type,
        String title,
        Long requirementId,
        String requirementCode,
        String requirementTitle,
        String stage,
        Long waitedMillis,
        String waitedText,
        String thresholdText,
        List<String> targetRoles,
        Long targetUserId,
        String actionHint,
        String navigateTo,
        Map<String, Object> extra,
        boolean approximate) {
}
