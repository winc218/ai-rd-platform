package com.bank.aird.service.codegen;

import com.bank.aird.infra.CommitFileActions;
import com.bank.aird.infra.ModelFilePathGate;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模型产出 → 待提交产物：<b>路径不可信就整批阻断，绝不降级</b>。
 *
 * <p><b>要钉死的缺陷</b>：{@code SkillOutputAdapter.resolveFileName:178-188} 在模型既没给
 * {@code fileName} 也没给 {@code path} 时，会补一个 {@code unknown-<i>} 当文件名。那是为了
 * 让 {@code artifact_result.file_name NOT NULL} 不炸——对「展示评审结果」够用，但拿它当仓库路径
 * 就是<b>把兜底值当成事实</b>：模型没给路径这件事被悄悄吞掉，页面上还会显示「已生成」。</p>
 *
 * <p><b>本类的立场</b>：{@code unknown-<i>} 一律进 rejected；内容为空同样进 rejected
 * （空文件提交进仓库等于制造半截代码）。任一条进 rejected → 抛
 * {@link ArtifactGateBlockedException}，带上<b>全部</b> rejected 供页面逐条展示，
 * 以及 {@code skillRunId}（执行留痕 id）让用户能自己去查模型原文。</p>
 *
 * <p><b>为什么不做 trim</b>：{@code content} 一旦被改写一行，提交进仓库的就不再是模型的输出，
 * 而这份代码将要进的是银行的生产仓库。这里逐字保留。</p>
 */
class ModelArtifactAdapterTest {

    private final ModelArtifactAdapter adapter = new ModelArtifactAdapter();

    /** 模型正常产出：路径、内容、变化类型都齐。 */
    private static Map<String, Object> file(String fileName, String content, String changeType) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (fileName != null) {
            m.put("fileName", fileName);
        }
        m.put("content", content);
        if (changeType != null) {
            m.put("changeType", changeType);
        }
        return m;
    }

    @Test
    void 全部路径可信_产出等量GenArtifact() {
        List<Map<String, Object>> files = List.of(
                file("src/main/java/com/bank/gen/A.java", "class A {}", "CREATE"),
                file("src/main/java/com/bank/gen/B.java", "class B {}", "MODIFY"));

        List<PlatformGenCoordinator.GenArtifact> artifacts = adapter.adapt(files, null);

        assertEquals(2, artifacts.size());
        assertEquals("src/main/java/com/bank/gen/A.java", artifacts.get(0).filePath());
        assertEquals("src/main/java/com/bank/gen/B.java", artifacts.get(1).filePath());
        assertTrue(artifacts.stream().noneMatch(a -> a.filePath().startsWith("unknown-")),
                "可信路径不得被改成 unknown-<i>");
    }

    @Test
    void 一个路径不可信_抛异常且异常里带全部rejected() {
        // 三个文件里两个路径不可信：阻断时必须把「两条」都带出来，而不是只报第一条
        List<Map<String, Object>> files = List.of(
                file("src/main/java/com/bank/gen/Ok.java", "class Ok {}", "CREATE"),
                file(null, "class NoPath {}", "CREATE"),
                file("   ", "class BlankPath {}", "CREATE"));

        ArtifactGateBlockedException e = assertThrows(ArtifactGateBlockedException.class,
                () -> adapter.adapt(files, 9001L));

        assertEquals(3, e.totalFiles(), "总文件数要如实报给页面");
        assertEquals(2, e.rejected().size(), "两条不可信路径都要带出来");
        assertEquals("", e.rejected().get(0).rawPath(),
                "模型没给路径 → rawPath 为空白串（与 ModelFilePathGate 的约定一致，页面按空白渲染）");
        assertEquals("   ", e.rejected().get(1).rawPath(), "空白路径原样带回，便于定位是哪个文件");
        assertEquals(9001L, e.skillRunId(), "执行留痕 id 要能传到页面");
        assertTrue(e.getMessage().contains("仓库未做任何改动"), "阻断文案必须说明仓库零改动");
        assertTrue(e.getMessage().contains("9001"), "阻断文案必须带出执行留痕 id");
    }

    @Test
    void 空files_抛异常_说明模型未产出文件() {
        ArtifactGateBlockedException e = assertThrows(ArtifactGateBlockedException.class,
                () -> adapter.adapt(List.of(), null));

        assertEquals(0, e.totalFiles());
        assertTrue(e.rejected().isEmpty());
        assertTrue(e.getMessage().contains("模型未产出任何文件"), "空产出要说清楚是「模型没给文件」，不是「提交成功」");
    }

    @Test
    void content为空的文件_拒() {
        List<Map<String, Object>> files = new ArrayList<>();
        files.add(file("src/main/java/com/bank/gen/Empty.java", "", "CREATE"));
        files.add(file("src/main/java/com/bank/gen/Null.java", null, "CREATE"));

        ArtifactGateBlockedException e = assertThrows(ArtifactGateBlockedException.class,
                () -> adapter.adapt(files, null));

        assertEquals(2, e.rejected().size());
        assertTrue(e.rejected().stream().allMatch(r -> r.reason().contains("内容为空")),
                "空内容要单独给理由，不能说成「路径不可信」");
    }

    @Test
    void changeType透传到GenArtifact() {
        // 透传 = 原样带下去，由 CommitFileActions 做别名归一。
        // 在这里抢着归一等于把「模型说的是什么」丢掉一次，出问题时无从复核。
        List<Map<String, Object>> files = List.of(
                file("src/main/java/com/bank/gen/C.java", "class C {}", "CREATE"),
                file("src/main/java/com/bank/gen/D.java", "class D {}", "MODIFY"));

        List<PlatformGenCoordinator.GenArtifact> artifacts = adapter.adapt(files, null);

        assertEquals("CREATE", artifacts.get(0).changeType());
        assertEquals("MODIFY", artifacts.get(1).changeType());
        assertEquals(CommitFileActions.CREATE, CommitFileActions.actionOf(artifacts.get(0).changeType()),
                "下游能把 CREATE 归一到 create");
        assertEquals(CommitFileActions.UPDATE, CommitFileActions.actionOf(artifacts.get(1).changeType()),
                "下游能把 MODIFY 归一到 update");
    }

    @Test
    void content逐字保留_不做任何trim或改写() {
        String raw = "package a;\n\n  \tpublic class E {\n    // 行尾有空格 \n}\n\n";
        List<Map<String, Object>> files = List.of(file("src/main/java/a/E.java", raw, "CREATE"));

        List<PlatformGenCoordinator.GenArtifact> artifacts = adapter.adapt(files, null);

        assertEquals(raw, artifacts.get(0).content(), "提交进仓库的内容必须与模型输出逐字相同");
    }

    @Test
    void 类名从路径推导且能取targetClass() {
        Map<String, Object> withTarget = file("src/main/java/com/bank/gen/F.java", "class F {}", "CREATE");
        withTarget.put("targetClass", "com.bank.gen.F");
        Map<String, Object> withoutTarget = file("src/main/java/com/bank/gen/G.java", "class G {}", "CREATE");

        List<PlatformGenCoordinator.GenArtifact> artifacts =
                adapter.adapt(List.of(withTarget, withoutTarget), null);

        assertEquals("com.bank.gen.F", artifacts.get(0).className(), "模型给了 targetClass 就用它");
        assertEquals("G", artifacts.get(1).className(), "没给就按文件名取简单类名");
    }

    @Test
    void 重复路径_整批阻断() {
        // 路径闸门会检出重复；这里只确认 adapter 没有自己「去重后继续」
        List<Map<String, Object>> files = List.of(
                file("src/main/java/com/bank/gen/H.java", "class H1 {}", "CREATE"),
                file("src/main/java/com/bank/gen/H.java", "class H2 {}", "CREATE"));

        ArtifactGateBlockedException e = assertThrows(ArtifactGateBlockedException.class,
                () -> adapter.adapt(files, null));

        assertEquals(2, e.totalFiles());
        assertFalse(e.rejected().isEmpty());
    }

    @Test
    void path别名可用_when模型只给path() {
        // 对齐 SkillOutputAdapter 的取值顺序 fileName → path，但这里没有 unknown 兜底
        Map<String, Object> onlyPath = new LinkedHashMap<>();
        onlyPath.put("path", "src/main/java/com/bank/gen/I.java");
        onlyPath.put("content", "class I {}");

        List<PlatformGenCoordinator.GenArtifact> artifacts = adapter.adapt(List.of(onlyPath), null);

        assertEquals("src/main/java/com/bank/gen/I.java", artifacts.get(0).filePath());
    }

    @Test
    void 无skillRunId时_异常仍可读且不伪造id() {
        ArtifactGateBlockedException e = assertThrows(ArtifactGateBlockedException.class,
                () -> adapter.adapt(List.of(file(null, "class X {}", "CREATE")), null));

        assertNull(e.skillRunId());
        assertTrue(e.getMessage().contains("仓库未做任何改动"), "没有留痕 id 也要说清仓库现状");
        assertTrue(e.getMessage().contains("未能取得执行留痕 id"), "没有 id 就如实说没有，不能编一个");
    }
}
