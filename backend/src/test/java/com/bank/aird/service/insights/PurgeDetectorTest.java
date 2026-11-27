package com.bank.aird.service.insights;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 本类名<b>不含</b> {@code Insights} 前缀，{@code -Dtest='Insights*'} 匹配不到它；
 * 跑本主题请用 {@code -Dtest='Insights*,PurgeDetectorTest'}。<b>本类是 AC8 的唯一证据</b>
 * —— 漏跑它，AC8 等于没测（命令仍会显示 BUILD SUCCESS）。
 *
 * <p>AC8 的<b>全部三个场景</b>—— 纯单测，不启 Spring、不碰数据库。</p>
 *
 * <p><b>为什么必须这样测</b>：判据的真身是"四个数喂进去得到什么"。测试库是
 * {@code jdbc:h2:mem:aird;...;DB_CLOSE_DELAY=-1}，同 JVM 内被所有 {@code @SpringBootTest}
 * 共享，{@code DataInitializer} 没有 {@code @Profile}/{@code @ConditionalOn}
 * （唯一出口是 {@code if (userRepository.count() > 0) return;}），
 * 所以<b>任何集成测试拿到的都是"被种子填满的库"</b>，造不出空基线。
 * <b>空的不是数据库，是这四个入参。</b></p>
 *
 * <p>用例与设计 §8.2.1 给出的 5 条一一对应，其中第二条刻意与第一条入参完全相同——
 * 那正是本轮最关键的事实：<b>演示库与全新空库在判据眼里长得一模一样</b>，
 * 因为演示库不写 audit_log、也不建 generation_task。</p>
 */
class PurgeDetectorTest {

    @Test
    @DisplayName("AC2 全新空库：两条正面证据都没有 → 不报")
    void freshDatabaseNoBanner() {
        assertFalse(PurgeDetector.purgeSuspected(null, 0L, 0L, 0L));
    }

    @Test
    @DisplayName("AC8① 演示库形态：10 需求 / 18 审批 / 0 审计 / 0 生成任务 → 不报")
    void demoSeedShapeNoBanner() {
        // 入参与「全新空库」完全相同 —— 这正是要钉死的事实。
        // 演示库有业务数据，但既没有 DATA_PURGE 那一条，也没有 generation_task；
        // 分支 A 与分支 B 都不命中，所以不报。**不是**"命中了某个不报的分支"。
        assertFalse(PurgeDetector.purgeSuspected(null, 0L, 0L, 0L),
                "演示库必须不误报：AC8① 是硬要求，每次部署都弹一次横幅等于没有横幅");
    }

    @Test
    @DisplayName("AC8② 清除过 AUDIT 域：只剩一条 DATA_PURGE 审计、且存在生成任务 → 报")
    void auditPurgedBanner() {
        assertTrue(PurgeDetector.purgeSuspected("DATA_PURGE", 0L, 1L, 5L),
                "分支 A：清除动作自己补写的那一条审计是 latest，且业务审计为 0");
    }

    @Test
    @DisplayName("正常在跑的库：最新动作是业务动作、业务审计 4199 条 → 不报")
    void healthyDatabaseNoBanner() {
        assertFalse(PurgeDetector.purgeSuspected("STAGE_CONFIRM", 4199L, 4200L, 530L));
    }

    @Test
    @DisplayName("分支 A 与分支 B 都只认正面证据：审计为空但有生成任务 → 报（分支 B）")
    void branchBWhenAuditEmptyButGenerationExists() {
        assertTrue(PurgeDetector.purgeSuspected(null, 0L, 0L, 1L),
                "分支 B：一条审计都没有，却有真实生成事实 → 说明曾经用过但审计没了");
        assertFalse(PurgeDetector.purgeSuspected(null, 0L, 0L, 0L));
    }

    @Test
    @DisplayName("边界：DATA_PURGE 是 latest 但之后已有业务审计 → 不报（横幅该消失）")
    void branchANeedsZeroBusinessAudit() {
        assertFalse(PurgeDetector.purgeSuspected("DATA_PURGE", 1L, 2L, 5L),
                "清除后用户又做了业务动作 → 统计已完整，缺的只是清除前的趋势，且当时已在确认框告知");
    }

    @Test
    @DisplayName("边界：latest 是 DATA_PURGE 但一条业务审计都没有、总数也为 1 → 报（与分支 B 无关）")
    void branchAAloneIsEnough() {
        assertTrue(PurgeDetector.purgeSuspected("DATA_PURGE", 0L, 1L, 0L),
                "只用过①人工确认、没跑过 AI 生成的库被清 AUDIT 后：分支 A 仍命中");
    }

    @Test
    @DisplayName("evidence：报的时候必须能说清是哪条分支（页面与本接口都要能解释）")
    void evidenceExplainsWhichBranch() {
        assertEquals("分支A：最新审计为 DATA_PURGE 且无业务审计",
                PurgeDetector.evidence("DATA_PURGE", 0L, 1L, 5L));
        assertEquals("分支B：审计为空但存在生成任务",
                PurgeDetector.evidence(null, 0L, 0L, 3L));
        assertEquals("无", PurgeDetector.evidence("STAGE_CONFIRM", 10L, 11L, 3L));
    }
}
