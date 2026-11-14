package com.bank.aird.service.codegen;

import com.bank.aird.entity.RepoMemoryChunk;
import com.bank.aird.entity.RepoMemoryIndex;
import com.bank.aird.enums.IndexStatus;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「仓库索引能不能用」与「索引里一个文件都没有」<b>必须是两件事</b>。
 *
 * <p><b>这是 Chief 抓到的一个会让闸门空转的缺陷</b>：{@code findByRepoId} 对
 * 「从没建过索引的仓库」和「建过索引但仓库确实是空的」都返回空 {@code List}。
 * 如果两者都传空 {@code Set} 给 {@code actionOfOrInfer}，那么没建索引的仓库里
 * <b>所有文件都会被判成「新建」而顺利通过</b>——闸门看着在，实际一次都不会阻断。</p>
 *
 * <p>所以本类钉死映射：</p>
 * <ul>
 *   <li>没有索引记录 → {@code null}（不可用 → 缺失 changeType 时阻断）；</li>
 *   <li>有记录但状态是 {@code NOT_INDEXED} / {@code INDEXING} / {@code FAILED} → {@code null}；</li>
 *   <li>状态是 {@code INDEXED} / {@code INCREMENTAL} → 返回真实路径集（可以是空集，
 *       那表示「仓库确实没有已索引的文件」，此时新建是合理判断）。</li>
 * </ul>
 */
class RepoIndexAvailabilityTest {

    private static RepoMemoryIndex index(IndexStatus status) {
        RepoMemoryIndex idx = new RepoMemoryIndex();
        idx.setRepoId(7L);
        idx.setStatus(status);
        return idx;
    }

    private static RepoMemoryChunk chunk(String path) {
        RepoMemoryChunk c = new RepoMemoryChunk();
        c.setRepoId(7L);
        c.setFilePath(path);
        return c;
    }

    // ---------- 不可用：必须返回 null（阻断），不许返回空 Set ----------

    @Test
    void 从没建过索引_返回null而不是空集() {
        assertNull(PlatformGenCoordinator.indexedPathsOf(null, List.of()),
                "没有索引记录 = 索引不可用。返回空集会把它误当成「仓库是空的，"
                        + "所以全是新建」，闸门直接空转");
    }

    @Test
    void 状态为未索引_返回null() {
        assertNull(PlatformGenCoordinator.indexedPathsOf(index(IndexStatus.NOT_INDEXED), List.of()));
    }

    @Test
    void 状态为索引中_返回null() {
        assertNull(PlatformGenCoordinator.indexedPathsOf(index(IndexStatus.INDEXING), List.of()),
                "索引还没建完，此时的路径集不完整，只能当不可用");
    }

    @Test
    void 状态为失败_返回null() {
        assertNull(PlatformGenCoordinator.indexedPathsOf(index(IndexStatus.FAILED), List.of()),
                "上次索引失败，库里的片段可能是半截的，不能用来判断「文件是否存在」");
    }

    @Test
    void 状态为未索引但库里残留片段_仍然返回null() {
        // 失败后残留的片段最危险：看起来有数据，实际不完整
        assertNull(PlatformGenCoordinator.indexedPathsOf(index(IndexStatus.NOT_INDEXED),
                        List.of(chunk("src/main/java/A.java"))),
                "状态不可用时，即使残留片段也必须忽略——半截的索引比没有索引更会骗人");
    }

    // ---------- 可用：返回真实路径集 ----------

    @Test
    void 状态为已索引_返回真实路径集() {
        Set<String> paths = PlatformGenCoordinator.indexedPathsOf(index(IndexStatus.INDEXED),
                List.of(chunk("src/main/java/A.java"), chunk("src/main/java/B.java")));

        assertNotNull(paths, "索引可用时必须返回集合，不是 null");
        assertEquals(Set.of("src/main/java/A.java", "src/main/java/B.java"), paths);
    }

    @Test
    void 状态为增量更新_也算可用() {
        Set<String> paths = PlatformGenCoordinator.indexedPathsOf(index(IndexStatus.INCREMENTAL),
                List.of(chunk("src/main/java/A.java")));

        assertNotNull(paths, "增量更新后索引仍然可用");
        assertEquals(Set.of("src/main/java/A.java"), paths);
    }

    @Test
    void 已索引但仓库确实为空_返回空集() {
        Set<String> paths = PlatformGenCoordinator.indexedPathsOf(index(IndexStatus.INDEXED), List.of());

        assertNotNull(paths, "已索引 + 空仓库是「可用且为空」，与「不可用」是两件事");
        assertTrue(paths.isEmpty(), "空仓库里任何文件都是新建，这是正确判断，不该阻断");
    }

    // ---------- 归一：与提交层的路径口径一致 ----------

    @Test
    void 反斜杠归一为斜杠() {
        Set<String> paths = PlatformGenCoordinator.indexedPathsOf(index(IndexStatus.INDEXED),
                List.of(chunk("src\\main\\java\\A.java")));

        assertEquals(Set.of("src/main/java/A.java"), paths,
                "不归一的话，模型给斜杠路径、索引存反斜杠路径，永远匹配不上，"
                        + "所有已存在文件都会被当成新建");
    }

    @Test
    void 空白与null路径被丢弃() {
        Set<String> paths = PlatformGenCoordinator.indexedPathsOf(index(IndexStatus.INDEXED),
                List.of(chunk(null), chunk(""), chunk("   "), chunk("src/A.java")));

        assertEquals(Set.of("src/A.java"), paths, "脏路径要丢掉，不能污染判定");
    }

    @Test
    void null片段列表也能处理() {
        Set<String> paths = PlatformGenCoordinator.indexedPathsOf(index(IndexStatus.INDEXED), null);

        assertNotNull(paths);
        assertTrue(paths.isEmpty());
    }
}
