package com.bank.aird.service.codegen;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 计划范围过滤（P0-1）的判据。
 *
 * <p>本类只有纯函数，不起 Spring：过滤器的语义是"给定清单，留下哪些、丢掉哪些"，
 * 与数据库、模型都无关。一旦它需要起容器才能测，说明职责跑偏了。</p>
 */
@DisplayName("P0-1 计划范围过滤：清单外一律丢弃，空清单一个字节都不动")
class PlanScopeFilterTest {

    private static PlatformGenCoordinator.GenArtifact artifact(String path) {
        return new PlatformGenCoordinator.GenArtifact(path, "Cls", "class Cls {}", false, "create");
    }

    /**
     * 【AC1c / j03】空清单 = 不过滤，且<b>返回同一个引用</b>。
     *
     * <p>为什么必须用 {@code assertSame} 而不是 {@code assertEquals}：
     * 关闭态"零影响"的证据就是"连列表都没被复制/重建过"。
     * 若实现改成 {@code List.copyOf(artifacts)}，{@code assertEquals} 仍然绿——
     * 而那种绿掩盖了"每次都白拷一份大列表"和"下面某处可能真的动了元素"两种风险。
     */
    @Test
    @DisplayName("j03 空清单返回同一引用（关闭态零影响）")
    void j03_nullScopePassThrough() {
        List<PlatformGenCoordinator.GenArtifact> input = List.of(artifact("a/A.java"), artifact("a/B.java"));
        PlanScopeFilter.Result r = PlanScopeFilter.filter(input, null);
        assertSame(input, r.kept(), "空清单必须原样返回同一个 List 引用");
        assertFalse(r.hasDiscarded());
        assertTrue(r.discarded().isEmpty());

        PlanScopeFilter.Result r2 = PlanScopeFilter.filter(input, List.of());
        assertSame(input, r2.kept(), "空集合与 null 同义：都表示不过滤");
    }

    /**
     * 【AC7 / j17】清单外的路径被丢弃，清单内的保留且**顺序不变**。
     *
     * <p>顺序不变是判据的一部分：产物落库按路径排序，但补丁包与提交顺序按入参顺序，
     * 过滤时顺手排序会让"这次提交的文件顺序"与模型给出的顺序不一致。
     */
    @Test
    @DisplayName("j17 清单内的保留、清单外的进 discarded（顺序不变）")
    void j17_discardOutOfPlan() {
        List<PlatformGenCoordinator.GenArtifact> input = List.of(
                artifact("src/main/java/com/bank/gen/B.java"),
                artifact("src/main/java/com/bank/gen/A.java"),
                artifact("src/main/java/com/bank/gen/Overreach.java"));
        PlanScopeFilter.Result r = PlanScopeFilter.filter(input, List.of(
                "src/main/java/com/bank/gen/B.java",
                "src/main/java/com/bank/gen/A.java"));
        assertEquals(List.of("src/main/java/com/bank/gen/B.java", "src/main/java/com/bank/gen/A.java"),
                r.kept().stream().map(PlatformGenCoordinator.GenArtifact::filePath).toList(),
                "保留项必须按入参原顺序，不得重排");
        assertEquals(List.of("src/main/java/com/bank/gen/Overreach.java"), r.discarded(),
                "越界路径必须被点名记下来（丢弃可以，不能无声）");
        assertTrue(r.hasDiscarded());
    }

    /** 清单里给的是带空格的路径：按 trim 后比对，不因为一个空格把整个文件丢掉。 */
    @Test
    @DisplayName("j17b 清单路径两端空白不影响匹配")
    void j17b_trimmedKeepPaths() {
        List<PlatformGenCoordinator.GenArtifact> input = List.of(artifact("a/A.java"));
        PlanScopeFilter.Result r = PlanScopeFilter.filter(input, List.of("  a/A.java  "));
        assertEquals(1, r.kept().size());
        assertTrue(r.discarded().isEmpty());
    }

    /** 【AC8 的边界】清单内全都没产出：kept 为空、discarded 也为空——由调用方判"未产出"。 */
    @Test
    @DisplayName("清单内一个都没产出：kept 空且 discarded 空，不把未产出误记成越界")
    void j18b_allMissingIsNotDiscard() {
        List<PlatformGenCoordinator.GenArtifact> input = List.of(artifact("a/Overreach.java"));
        PlanScopeFilter.Result r = PlanScopeFilter.filter(input, List.of("a/Wanted.java"));
        assertTrue(r.kept().isEmpty());
        assertEquals(List.of("a/Overreach.java"), r.discarded(),
                "模型产出的那个不在清单里 → 它确实是越界，不是'未产出'");
    }

    /** 入参为 null（模型什么都没给）：不抛 NPE，返回两个空表。 */
    @Test
    @DisplayName("j17c 产物为 null 不抛异常")
    void j17c_nullArtifacts() {
        PlanScopeFilter.Result r = PlanScopeFilter.filter(null, List.of("a/A.java"));
        assertTrue(r.kept().isEmpty());
        assertTrue(r.discarded().isEmpty());
    }
}
