package com.bank.aird.ai;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.entity.SpecDocument;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.service.MockAiService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * <b>Mock 留痕必须显式写 {@code needsHumanConfirm=false}</b>，不许靠「键缺失」表达。
 *
 * <p><b>为什么必须写</b>：{@code needsHumanConfirm} 驱动门禁拦不拦。改 fail-closed 之后，
 * 「键缺失」会被判成「不知道 → 要求人工核对」，于是所有 Mock 行会立刻把 ④⑧ 演示流程全部卡住；
 * 下一个人为了跑通演示，就会把它改回 fail-open——<b>一个「不知道」没有被显式记录，改 fail-closed
 * 就是在把沉默当事实来读</b>。</p>
 *
 * <p>Mock 阶段不需要人工核对，这个结论是对的（不走解析链就没有级别），它只是<b>从沉默里默认出来的</b>，
 * 不是从事实推出来的。所以要 fail-closed，先补上事实。</p>
 *
 * <p><b>为什么钉键而不钉 {@code ai_mode} 分支</b>：{@code return !"MOCK".equals(row.getAiMode())}
 * 这种读侧推断是把「MOCK 是唯一合法的缺席者」永久刻进读侧——今天成立，明天任何新路径忘了写这个键，
 * 读侧就会用一条旧规则去解释它。<b>每个写者说自己的答案</b>，读侧不猜。</p>
 */
class MockGatewayNeedsHumanConfirmKeyTest {

    private final SkillExecutionLogRepository logRepository = mock(SkillExecutionLogRepository.class);

    private List<SkillExecutionLog> runAndCaptureRows() {
        AiRunRecorder recorder = new AiRunRecorder(logRepository, new IdGenerator(), passThroughTx());
        List<SkillExecutionLog> saved = new ArrayList<>();
        when(logRepository.save(any(SkillExecutionLog.class))).thenAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return inv.getArgument(0);
        });

        MockAiGateway gateway = new MockAiGateway(mock(MockAiService.class), recorder);

        Requirement req = new Requirement();
        req.setId(1001L);
        req.setContentText("实现批量转账结果通知");
        AiCallContext ctx = AiCallContext.of(SkillStageEnum.SPEC_REVIEW, MergedStageEnum.SPEC_REVIEW, 1001L);
        gateway.specReview(ctx, req, mock(SpecDocument.class));
        return saved;
    }

    @Test
    @DisplayName("M1 Mock 留痕的 exec_result_json 必须含 needsHumanConfirm 且为 false（修复前红：键根本不存在）")
    void mockRowWritesExplicitFalse() {
        List<SkillExecutionLog> rows = runAndCaptureRows();
        assertNotNull(rows, "Mock 调用必须留痕");
        assertEquals(1, rows.size(), "一次 Mock 调用一条留痕，实际=" + rows.size());

        SkillExecutionLog row = rows.get(0);
        assertEquals("MOCK", row.getAiMode(), "Mock 行的 ai_mode 必须是 MOCK");
        Map<String, Object> json = com.bank.aird.common.JsonUtil.fromJson(
                row.getExecResultJson(), Map.class);
        assertNotNull(json, "留痕 JSON 必须可解析，实际=" + row.getExecResultJson());
        assertEquals(Boolean.FALSE, json.get("needsHumanConfirm"),
                "Mock 行必须显式写 needsHumanConfirm=false：它是事实（不走解析链 → 不需要人工核对），"
                        + "不是默认值。键缺失会被 fail-closed 的门禁判成「不知道」而卡住 ④⑧。"
                        + "实际 JSON=" + row.getExecResultJson());
    }

    /** 直通事务管理器：{@code TransactionTemplate.execute} 直接执行回调。 */
    private static org.springframework.transaction.PlatformTransactionManager passThroughTx() {
        return new org.springframework.transaction.PlatformTransactionManager() {
            @Override
            public org.springframework.transaction.TransactionStatus getTransaction(
                    org.springframework.transaction.TransactionDefinition definition) {
                return new org.springframework.transaction.support.SimpleTransactionStatus();
            }

            @Override
            public void commit(org.springframework.transaction.TransactionStatus status) {
                // no-op
            }

            @Override
            public void rollback(org.springframework.transaction.TransactionStatus status) {
                // no-op
            }
        };
    }
}
