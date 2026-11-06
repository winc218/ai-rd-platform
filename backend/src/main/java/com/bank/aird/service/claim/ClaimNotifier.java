package com.bank.aird.service.claim;

/**
 * 催办通知渠道抽象（对齐 07 §19.2）。
 *
 * <p>渠道：{@code IN_APP}（站内，复用待办/消息中心，由 {@code TodoService} 聚合呈现）、
 * {@code EMAIL}（复用平台邮件能力）、{@code IM}（企业 IM，可配）。无外部能力时由
 * {@link MockClaimNotifier} 提供 Mock 实现，保证催办链路可运行、幂等可测。</p>
 */
public interface ClaimNotifier {

    /**
     * 发送一次催办通知。
     *
     * @param channel      渠道（IN_APP / EMAIL / IM）
     * @param targetUserId 接收人（主：牵头人；抄送：管理员）
     * @param context      催办上下文
     * @return 是否发送成功
     */
    boolean send(String channel, Long targetUserId, ClaimRemindContext context);

    /**
     * 催办上下文（提醒内容所需字段，对齐 07 §19.2「提醒内容」）。
     */
    record ClaimRemindContext(
            Long codeGenTaskId,
            Long requirementId,
            Long repoId,
            String mrUrl,
            long waitDays,
            int round,
            Long leaderId,
            String leaderName,
            boolean ccAdmin) {
    }
}
