package com.bank.aird.service.claim;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 催办通知的 <b>Mock / 兜底实现</b>（对齐 07 §19.2）。
 *
 * <p>平台当前未接入真实邮件/IM 网关，此实现以日志落地「已发送」并返回成功，
 * 使催办链路（触发 → 去重 → 记录 → 幂等）可运行、可测试；接入真实网关时替换为实际实现即可
 * （{@link ClaimNotifier} 为可替换接口）。站内渠道由 {@code TodoService} 聚合呈现。</p>
 */
@Component
public class MockClaimNotifier implements ClaimNotifier {

    private static final Logger log = LoggerFactory.getLogger(MockClaimNotifier.class);

    @Override
    public boolean send(String channel, Long targetUserId, ClaimRemindContext context) {
        log.info("[催办-{}] task={} 需求={} 仓库={} MR={} 等待={}天 第{}轮 → 接收人 userId={}（牵头人={}）",
                channel, context.codeGenTaskId(), context.requirementId(), context.repoId(),
                context.mrUrl(), context.waitDays(), context.round(), targetUserId,
                context.leaderName());
        return true;
    }
}
