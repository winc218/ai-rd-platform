package com.bank.aird.service.codegen;

import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 交付依据选择器：<b>「这个需求在这个仓库算什么交付」的判据</b>。
 *
 * <p><b>为什么这个类值得单独测</b>：它同时决定两件不该出错的事——⑥ 放不放行（门禁）
 * 和证据链挂谁的提交 sha（审计件）。两者都不会在错的时候报错，只会得出一个看起来正常的错结论。
 * 本类是全仓唯一口径，所以这里的每条断言都等于两处调用的行为。</p>
 *
 * <p>数据全部手工构造：这类判据的输入只有两个实体，用 Spring 容器跑一遍只是把「没造出来」
 * 变成「跑得慢」，反而看不出是哪一条判据在起作用。</p>
 */
class DeliveryBasisSelectorTest {

    private static CodeGenTask task(long id, Long repoId, CodeGenMode mode, CodeGenStatus status) {
        CodeGenTask t = new CodeGenTask();
        t.setId(id);
        t.setRequirementId(900L);
        t.setRepoId(repoId);
        t.setMode(mode);
        t.setStatus(status);
        t.setBranchName("feature/REQ-X");
        return t;
    }

    private static CodeGenVerifyRecord record(Long taskId, boolean passed, boolean commitExists) {
        CodeGenVerifyRecord r = new CodeGenVerifyRecord();
        r.setId(taskId * 10);
        r.setCodeGenTaskId(taskId);
        r.setBranchExists(true);
        r.setCommitExists(commitExists);
        r.setPassed(passed);
        return r;
    }

    @Test
    @DisplayName("核心：已核对提交胜过「更新但没核对」的任务——这是本类存在的唯一理由")
    void verifiedCommitBeatsNewerUnverifiedTask() {
        // A 昨天提交并核对通过；B 今天刚发起，什么都没提交
        CodeGenTask a = task(100, 7L, CodeGenMode.PLATFORM, CodeGenStatus.FAILED);
        a.setCommitSha("aaaaaaa1111");
        CodeGenTask b = task(200, 7L, CodeGenMode.PLATFORM, CodeGenStatus.GENERATING);

        DeliveryBasisSelector.Pick pick = DeliveryBasisSelector.select(
                List.of(a, b), Map.of(100L, record(100L, true, true)));

        assertEquals(100L, pick.task().getId(),
                "不许取 id 最大的那条：B 只是刚发起，A 才是已交付的那份");
        assertEquals(DeliveryBasisSelector.Basis.VERIFIED_COMMIT, pick.basis());
        assertTrue(pick.basis().releasable(), "已核对提交必须能作为放行依据");
        assertEquals(2, pick.alternativeCount(), "两份产物并存这件事要如实摊出来");
    }

    @Test
    @DisplayName("路径C 形态：任务终态 FAILED 但提交已核对 → 仍然就绪（状态不是交付证据）")
    void failedTaskWithVerifiedCommitIsReady() {
        // 用户 2026-12-03 定的方向：平台不推送，人本地提交、回平台核对。
        // 这条路上平台的终态就是 FAILED——失败的是「平台代 push」，不是产物。
        CodeGenTask c = task(300, 8L, CodeGenMode.PLATFORM, CodeGenStatus.FAILED);
        c.setCommitSha("bbbbbbb2222");

        DeliveryBasisSelector.Pick pick = DeliveryBasisSelector.select(
                List.of(c), Map.of(300L, record(300L, true, true)));

        assertEquals(DeliveryBasisSelector.Basis.VERIFIED_COMMIT, pick.basis());
        assertTrue(pick.basis().releasable(),
                "按状态判就绪会让路径C 的产物永远不就绪——那正是改这一处要修的东西");
    }

    @Test
    @DisplayName("有 sha 但没核对结论 → 仅「已声明提交」，不得作为放行依据")
    void declaredCommitIsNotReleasable() {
        CodeGenTask t = task(400, 9L, CodeGenMode.PLATFORM, CodeGenStatus.FAILED);
        t.setCommitSha("ccccccc3333");

        DeliveryBasisSelector.Pick pick = DeliveryBasisSelector.select(List.of(t), Map.of());

        assertEquals(DeliveryBasisSelector.Basis.COMMIT_DECLARED, pick.basis());
        assertFalse(pick.basis().releasable(),
                "「人说提交了」和「平台查过」是两件事，前者不能放行");
        assertTrue(pick.label().contains("ccccccc3"), "文案要带提交短 sha，人才知道说的是哪一次：" + pick.label());
        assertTrue(pick.label().contains("未核对"), "没核对这件事必须写在脸上：" + pick.label());
    }

    @Test
    @DisplayName("核对不通过（passed=false）不算已核对，哪怕 commit 确实存在")
    void failedVerifyDoesNotCount() {
        CodeGenTask t = task(500, 10L, CodeGenMode.PLATFORM, CodeGenStatus.FAILED);
        t.setCommitSha("ddddddd4444");

        DeliveryBasisSelector.Pick pick = DeliveryBasisSelector.select(
                List.of(t), Map.of(500L, record(500L, false, true)));

        assertEquals(DeliveryBasisSelector.Basis.COMMIT_DECLARED, pick.basis());
        assertFalse(pick.basis().releasable());
    }

    @Test
    @DisplayName("没有 sha 却有 passed=true → 不算已核对（没东西可核，结论无效）")
    void passedWithoutShaIsNotVerified() {
        CodeGenTask t = task(600, 11L, CodeGenMode.PLATFORM, CodeGenStatus.GENERATED);

        DeliveryBasisSelector.Pick pick = DeliveryBasisSelector.select(
                List.of(t), Map.of(600L, record(600L, true, true)));

        assertEquals(DeliveryBasisSelector.Basis.NONE, pick.basis(),
                "回查记录挂在没有提交的任务上，说明这条记录说的不是这次交付");
    }

    @Test
    @DisplayName("模式A：MR 已建 → MR_OPENED（路径A 保留时的依据）")
    void mrOpenedIsReleasable() {
        CodeGenTask t = task(700, 12L, CodeGenMode.PLATFORM, CodeGenStatus.REVIEWING);
        t.setMrIid("31");

        DeliveryBasisSelector.Pick pick = DeliveryBasisSelector.select(List.of(t), Map.of());

        assertEquals(DeliveryBasisSelector.Basis.MR_OPENED, pick.basis());
        assertTrue(pick.basis().releasable());
        assertEquals("已建 MR !31", pick.label());
    }

    @Test
    @DisplayName("有 mrIid 但状态不在白名单（如 FAILED）→ 不算 MR_OPENED，别让历史脏数据放行")
    void mrIidWithWrongStatusIsNotReady() {
        CodeGenTask t = task(800, 13L, CodeGenMode.PLATFORM, CodeGenStatus.FAILED);
        t.setMrIid("31");

        assertEquals(DeliveryBasisSelector.Basis.NONE,
                DeliveryBasisSelector.select(List.of(t), Map.of()).basis());
    }

    @Test
    @DisplayName("模式B：VERIFIED → LOCAL_VERIFIED；PLAN_PENDING 不是就绪态")
    void localModeUsesVerifiedStatus() {
        CodeGenTask ok = task(900, 14L, CodeGenMode.LOCAL, CodeGenStatus.VERIFIED);
        CodeGenTask plan = task(901, 15L, CodeGenMode.LOCAL, CodeGenStatus.PLAN_PENDING);

        assertTrue(DeliveryBasisSelector.select(List.of(ok), Map.of()).basis().releasable());
        assertFalse(DeliveryBasisSelector.select(List.of(plan), Map.of()).basis().releasable(),
                "计划态零产物，一旦判就绪下游会按「已交付」去推流程");
    }

    @Test
    @DisplayName("没有任务时 basis=NONE 且 task=null（界面靠它显示「未发起」）")
    void emptyCandidates() {
        DeliveryBasisSelector.Pick pick = DeliveryBasisSelector.select(List.of(), Map.of());

        assertNull(pick.task());
        assertEquals(DeliveryBasisSelector.Basis.NONE, pick.basis());
        assertEquals(0, pick.alternativeCount());
        assertEquals("未发起", pick.label());
    }

    @Test
    @DisplayName("同档取 id 最大：两份都已核对时，报最新那次")
    void sameTierTakesNewest() {
        CodeGenTask older = task(1000, 16L, CodeGenMode.PLATFORM, CodeGenStatus.FAILED);
        older.setCommitSha("1111111");
        CodeGenTask newer = task(1001, 16L, CodeGenMode.PLATFORM, CodeGenStatus.FAILED);
        newer.setCommitSha("2222222");

        DeliveryBasisSelector.Pick pick = DeliveryBasisSelector.select(
                List.of(older, newer),
                Map.of(1000L, record(1000L, true, true), 1001L, record(1001L, true, true)));

        assertEquals(1001L, pick.task().getId());
        assertTrue(pick.label().contains("2222222"));
    }

    @Test
    @DisplayName("可放行的档位恰好三档——多一档（如「仅声明提交」）就会放行没核对的东西")
    void exactlyThreeReleasableTiers() {
        // 这条盯的是枚举上的一个决定，不是某条路径：将来有人「顺手」把 COMMIT_DECLARED
        // 也标成可放行（比如为了少几次阻断），所有具体用例都可能还是绿的，
        // 只有这一条会红——因为它在问「集合本身有没有变」。
        assertEquals(
                java.util.EnumSet.of(
                        DeliveryBasisSelector.Basis.VERIFIED_COMMIT,
                        DeliveryBasisSelector.Basis.MR_OPENED,
                        DeliveryBasisSelector.Basis.LOCAL_VERIFIED),
                java.util.Arrays.stream(DeliveryBasisSelector.Basis.values())
                        .filter(DeliveryBasisSelector.Basis::releasable)
                        .collect(java.util.stream.Collectors.toCollection(
                                () -> java.util.EnumSet.noneOf(DeliveryBasisSelector.Basis.class))));
    }

    @Test
    @DisplayName("latestByTask：同一任务多次回查只留最新一条（仓储按 verifyTime 倒序给）")
    void latestByTaskKeepsNewest() {
        CodeGenVerifyRecord newest = record(5L, true, true);
        newest.setId(99L);
        CodeGenVerifyRecord older = record(5L, false, false);
        older.setId(98L);

        Map<Long, CodeGenVerifyRecord> latest = DeliveryBasisSelector.latestByTask(List.of(newest, older));

        assertEquals(1, latest.size());
        assertEquals(99L, latest.get(5L).getId(), "倒序入参下第一次出现的那条就是最新");
    }
}
