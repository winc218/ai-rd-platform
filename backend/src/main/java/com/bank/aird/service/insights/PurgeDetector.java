package com.bank.aird.service.insights;

/**
 * 清除后审计缺失的判据（设计 §0.3 定死的东西）—— <b>纯静态、无 Spring 依赖</b>。
 *
 * <p><b>为什么必须抽成纯函数</b>：这条判据是 AC8 的全部。它的三种场景
 * （全新空库 / 演示库 / 真实清除后）在集成测试里<b>造不出来</b>——测试库是
 * {@code jdbc:h2:mem:aird;...;DB_CLOSE_DELAY=-1}，同 JVM 内被所有
 * {@code @SpringBootTest} 共享，{@code DataInitializer} 又没有
 * {@code @Profile}/{@code @ConditionalOn}（唯一出口是
 * {@code if (userRepository.count() > 0) return;}），所以任何集成测试拿到的都是
 * "被种子填满的库"。判据要验的是"给这四个数会得出什么"，那就把四个数当入参。
 * <b>空的不是数据库，是这四个入参。</b></p>
 *
 * <p><b>判据原文（不要"简化"成 COUNT(audit_log)=0）</b>：</p>
 * <pre>
 * purgeSuspected =
 *     ( latestAuditAction == "DATA_PURGE" &amp;&amp; businessAuditCount == 0 )   // 分支 A
 *  || ( totalAuditCount == 0 &amp;&amp; generationTaskCount &gt; 0 )              // 分支 B
 * </pre>
 *
 * <p><b>为什么不能只用 {@code COUNT(audit_log)=0}</b>：清除动作自己会补写一条
 * {@code DATA_PURGE} 审计（{@code DataPurgeService.java:320-321}），所以<b>真实清除之后
 * 审计数恰好是 1，永远不是 0</b> —— 那个判据在真实场景里恒假，横幅永不出现（PRD 缺陷 C1）。
 * 反过来，全新演示库播种 0 条审计、却有 18 条审批与 4 个已完成需求，
 * 用"业务数据 &gt; 0 但审计 = 0"去判会<b>每次部署都误报</b>（PRD 缺陷 §0.2）。</p>
 *
 * <p><b>为什么分支 B 的锚是 {@code generation_task}</b>：{@code DataInitializer} 完全不建
 * generation_task（grep 计数 0），而任何真实需求只要过了 ②/③ 的 AI 生成就必有它；
 * 且它<b>不在</b> AUDIT 清除域（{@code PurgeDomainEnum} 的 AUDIT 域只有 audit_log +
 * skill_execution_log）→ 清除后它仍在。三个条件同时成立，这个锚是结构性的，不是启发式。</p>
 *
 * <p><b>已知残余（取舍：宁可漏报不可误报，AC8① 是硬要求）</b>：只用过 ① 人工确认、
 * 从未跑过 AI 生成的库被清除 AUDIT 后不会报；人工直接改库写 {@code stage_approval} 的也不会报。</p>
 */
public final class PurgeDetector {

    /** 清除动作写入的审计动作名（{@code DataPurgeService} 里那个字符串常量）。 */
    public static final String DATA_PURGE_ACTION = "DATA_PURGE";

    private PurgeDetector() {
    }

    /**
     * 判定"是否疑似被清除过而审计缺失"。
     *
     * @param latestAuditAction   最新一条审计的动作名（{@code audit_log ORDER BY created_at DESC, id DESC LIMIT 1}）；
     *                            审计表为空时为 null
     * @param businessAuditCount  {@code COUNT(audit_log WHERE action <> 'DATA_PURGE')}
     * @param totalAuditCount     {@code COUNT(audit_log)}
     * @param generationTaskCount {@code COUNT(generation_task)}
     * @return 命中任一分支为 true
     */
    public static boolean purgeSuspected(String latestAuditAction,
                                         long businessAuditCount,
                                         long totalAuditCount,
                                         long generationTaskCount) {
        // 分支 A：清除动作留下了它的那条审计，之后没有任何业务动作
        boolean branchA = DATA_PURGE_ACTION.equals(latestAuditAction) && businessAuditCount == 0L;
        // 分支 B：一条审计都没有，但存在真实的生成事实（= 这个库确实被用过）
        boolean branchB = totalAuditCount == 0L && generationTaskCount > 0L;
        return branchA || branchB;
    }

    /**
     * 证据说明（页面与本接口都要能解释"凭什么报"）。
     *
     * @param latestAuditAction   同 {@link #purgeSuspected}
     * @param businessAuditCount  同 {@link #purgeSuspected}
     * @param totalAuditCount     同 {@link #purgeSuspected}
     * @param generationTaskCount 同 {@link #purgeSuspected}
     * @return 「分支A：…」/「分支B：…」/「无」
     */
    public static String evidence(String latestAuditAction,
                                  long businessAuditCount,
                                  long totalAuditCount,
                                  long generationTaskCount) {
        if (DATA_PURGE_ACTION.equals(latestAuditAction) && businessAuditCount == 0L) {
            return "分支A：最新审计为 DATA_PURGE 且无业务审计";
        }
        if (totalAuditCount == 0L && generationTaskCount > 0L) {
            return "分支B：审计为空但存在生成任务";
        }
        return "无";
    }
}
