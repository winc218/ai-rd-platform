package com.bank.aird.service.codegen;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.CodeGenFile;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.repository.CodeGenFileRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

/**
 * 合并层（{@code GeneratedFileStore.applyRetriedFiles}）：<b>按路径就地更新，未勾选行一个字节不动</b>。
 *
 * <p>这个类是 AC1 / AC4（库内那一半）的落点。它测的<b>不是"能不能写进去"</b>，
 * 而是三件"看起来成功、实则错误"的形态：</p>
 * <ol>
 *   <li><b>误用整任务替换</b>：勾 1 个文件却把整版产物换成 1 行 → 另外两个文件从库里消失。
 *       用户导出的包里会少两个文件，而<b>导出不会报错</b>（{@code PatchBundleService} 只拒空产物集）。</li>
 *   <li><b>"删完重插"</b>：行数看着对，但 {@code created_at}/{@code id} 全变了——
 *       产物表从此回答不了"这个文件是哪一次生成的"。</li>
 *   <li><b>把模型多返回的新路径当"新增"插进去</b>：用户的包里凭空多一个文件。</li>
 * </ol>
 *
 * <h3>每条判据"改坏了会红在哪"（写在这里，因为变异验证时只有这一段能对上）</h3>
 * <ul>
 *   <li>把 {@code applyRetriedFiles} 换成 {@code saveForTask} → {@link #j01MergeKeepsPathSetAndLeavesUnselectedRowsByteIdentical}
 *       第一句 {@code rows.size()==3} 立刻红（只剩 1 行）；</li>
 *   <li>把"就地更新"改成"删完重插" → J01 的 {@code created_at} 相等断言红，J03 的 {@code id} 相等断言红；</li>
 *   <li>把未命中路径也插进去 → J02 的集合相等断言红（集合变大）；</li>
 *   <li>把 {@code REQUIRES_NEW} 降成 {@code REQUIRED} → {@link #j09MergeSurvivesOuterRollback} 红
 *       （外层回滚把合并一起带走了）；</li>
 *   <li>去掉"写失败即整体回滚" → {@link #j09WriteFailureLeavesRowsUntouched} 红。</li>
 * </ul>
 */
@SpringBootTest
class FileLevelRetryMergeTest {

    private static final String PATH_A = "src/main/java/com/bank/gen/AlphaService.java";
    private static final String PATH_B = "src/main/java/com/bank/gen/BetaService.java";
    private static final String PATH_C = "src/main/java/com/bank/gen/GammaService.java";
    private static final String PATH_NEW = "src/main/java/com/bank/gen/ModelInvented.java";

    private static final String CONTENT_A = "package com.bank.gen;\n\npublic class AlphaService {\n    void a() {}\n}\n";
    private static final String CONTENT_B = "package com.bank.gen;\n\npublic class BetaService {\n    void b() {}\n}\n";
    private static final String CONTENT_C = "package com.bank.gen;\n\npublic class GammaService {\n    void c() {}\n}\n";

    @Autowired
    private GeneratedFileStore store;
    @Autowired
    private CodeGenFileRepository fileRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private IdGenerator idGenerator;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @SpyBean
    private CodeGenFileRepository spiedFileRepository;

    private FileRetryFixtures fixtures;

    @BeforeEach
    void setUp() {
        fixtures = new FileRetryFixtures(idGenerator, requirementRepository, userStoryRepository,
                codeGenTaskRepository, store);
    }

    // ---------- J01 / AC1 ----------

    @Test
    @DisplayName("J01 勾 {B} 只重做 B：表仍 3 行、路径集合双向相等、A/C 四列与基线逐字节相同")
    void j01MergeKeepsPathSetAndLeavesUnselectedRowsByteIdentical() {
        Long taskId = fixtures.task("j01", CodeGenStatus.GENERATED, threeFiles()).taskId();
        Map<String, Row> baseline = snapshot(taskId);
        assertEquals(Set.of(PATH_A, PATH_B, PATH_C), baseline.keySet(), "夹具必须是 3 条不同路径");

        String newB = CONTENT_B + "\n// 第 1 轮按文件重做：只重写被勾选的路径\n";
        GeneratedFileStore.MergeReport report = store.applyRetriedFiles(taskId, List.of(PATH_B),
                List.of(FileRetryFixtures.artifact(PATH_B, newB, "MODIFY")));

        List<CodeGenFile> rows = fileRepository.findByTaskIdOrderByFilePathAsc(taskId);
        assertEquals(3, rows.size(),
                "勾 1 个文件后表必须还是 3 行。变成 1 行 = 走了 saveForTask（整任务替换），"
                        + "另外两个文件在库里消失，而导出不会报错——人拿到一个缺两个文件的包");

        Set<String> after = snapshot(taskId).keySet();
        assertTrue(after.containsAll(baseline.keySet()), "路径集合少了元素：" + after);
        assertTrue(baseline.keySet().containsAll(after),
                "路径集合多了元素（模型多返回的路径被落库了）：" + after);

        Map<String, Row> merged = snapshot(taskId);
        assertRowUnchanged(baseline.get(PATH_A), merged.get(PATH_A), "A 未勾选");
        assertRowUnchanged(baseline.get(PATH_C), merged.get(PATH_C), "C 未勾选");

        CodeGenFile rowB = byPath(rows, PATH_B);
        assertEquals(newB, rowB.getContent(), "勾选行的内容必须是模型给的那一版");
        assertEquals(FileRetryFixtures.sha256Hex(newB), rowB.getSha256(),
                "sha256 必须用独立实现算出来的值比（复用被测类等于自己证明自己）");

        assertEquals(1, report.updated());
        assertEquals(1, report.selected(), "勾选总数 N");
        assertEquals(1, report.returned(), "模型真返回的勾选路径数 M");
        assertTrue(report.allReturned(), "勾的路径全回来了 → 调用方可以报 SUCCESS");
        assertFalse(report.hasDiscarded(), "没有越界");
    }

    // ---------- J02 / AC4（库内那一半） ----------

    @Test
    @DisplayName("J02 模型多返回一个任务里原本没有的路径：不落库、进 extraDiscarded、集合仍等于原集合")
    void j02NewPathIsDiscardedAndNeverInserted() {
        Long taskId = fixtures.task("j02", CodeGenStatus.GENERATED, threeFiles()).taskId();
        Set<String> before = snapshot(taskId).keySet();
        String newB = CONTENT_B + "\n// 重写\n";

        GeneratedFileStore.MergeReport report = store.applyRetriedFiles(taskId, List.of(PATH_B),
                List.of(FileRetryFixtures.artifact(PATH_B, newB, "MODIFY"),
                        FileRetryFixtures.artifact(PATH_NEW, "package com.bank.gen;\n\npublic class ModelInvented {\n}\n", "CREATE")));

        Set<String> after = snapshot(taskId).keySet();
        assertEquals(before, after,
                "路径集合必须严格相等（⊆ 与 ⊇ 同时成立，不是数量相等——"
                        + "'掉一个又多一个'恰好抵消时只有集合断言抓得到）：before=" + before + " after=" + after);
        assertFalse(after.contains(PATH_NEW),
                "任务里原本没有的路径被插进去 → 用户的补丁包凭空多一个文件，而没有任何地方会说");
        assertEquals(List.of(PATH_NEW), report.extraDiscardedPaths(),
                "新路径属于'越界'的一个子类，必须被丢弃并记账");
        assertEquals(1, report.updated());
    }

    // ---------- J03 / AC1 + AC5（库内那一半） ----------

    @Test
    @DisplayName("J03 勾选行：content/sha256/change_hint 更新，created_at 与 id 不变")
    void j03UpdatedRowKeepsIdentityAndRehashes() {
        Long taskId = fixtures.task("j03", CodeGenStatus.GENERATED, threeFiles()).taskId();
        Row before = snapshot(taskId).get(PATH_B);
        assertNotNull(before.createdAt);
        String newB = CONTENT_B + "\n// 重写，第 1 轮\n";

        store.applyRetriedFiles(taskId, List.of(PATH_B),
                List.of(FileRetryFixtures.artifact(PATH_B, newB, "MODIFY")));

        Row after = snapshot(taskId).get(PATH_B);
        assertEquals(newB, after.content);
        assertEquals(FileRetryFixtures.sha256Hex(newB), after.sha256,
                "只更 content 不更 sha256 → 对账随后判 mismatched，而重做这边说'没越界'，两条结论互相打脸");
        assertEquals("update", after.changeHint,
                "change_hint 沿用 actionOf(模型声明)，与 saveForTask 同一套词（MODIFY → update）");
        assertEquals(before.createdAt, after.createdAt,
                "created_at 变了 = 这一行被删了重插，产物表从此回答不了'这个文件是哪一次生成的'");
        assertEquals(before.id, after.id, "id 变了同理：不是就地更新");
    }

    // ---------- J09：REQUIRES_NEW 的直接判据 ----------

    /**
     * 外层事务回滚之后，合并结果必须仍在。
     *
     * <p><b>为什么必须造一个"会回滚的外层事务"</b>：没有外层事务时，{@code REQUIRED} 与
     * {@code REQUIRES_NEW} 的行为完全一样（都只有一个事务），那条变异在这个形状下<b>照样绿</b>。
     * 而真实调用方（{@code FileLevelRetryService.retryFiles} → 审计/任务行写入）随时可能回滚，
     * 那时"已经报告成功"的合并会静默消失，用户手上却已经有"已更新 K 个文件"的页面。</p>
     */
    @Test
    @DisplayName("J09 外层事务回滚后合并仍在 —— REQUIRES_NEW 的直接判据")
    void j09MergeSurvivesOuterRollback() {
        Long taskId = fixtures.task("j09a", CodeGenStatus.GENERATED, threeFiles()).taskId();
        String newB = CONTENT_B + "\n// 外层会回滚，但这一版必须留住\n";

        TransactionTemplate outer = new TransactionTemplate(transactionManager);
        outer.executeWithoutResult(status -> {
            store.applyRetriedFiles(taskId, List.of(PATH_B),
                    List.of(FileRetryFixtures.artifact(PATH_B, newB, "MODIFY")));
            // 外层因为任何理由回滚（例如调用方随后的任务行写入失败）
            status.setRollbackOnly();
        });

        CodeGenFile rowB = byPath(fileRepository.findByTaskIdOrderByFilePathAsc(taskId), PATH_B);
        assertEquals(newB, rowB.getContent(),
                "外层事务已经回滚，合并结果必须还在。这里还是旧内容 = applyRetriedFiles 的传播级别"
                        + "从 REQUIRES_NEW 掉成了 REQUIRED，跟着外层一起滚了");
    }

    @Test
    @DisplayName("J09' 合并写库抛异常 → 产物仍是重做前那一整版，不出现半新半旧")
    void j09WriteFailureLeavesRowsUntouched() {
        Long taskId = fixtures.task("j09b", CodeGenStatus.GENERATED, threeFiles()).taskId();
        Map<String, Row> baseline = snapshot(taskId);

        // 夹具造完之后才让 saveAll 抛：真实触发点是唯一键冲突/连接断开一类的写入失败
        doThrow(new DataIntegrityViolationException("模拟合并写库失败"))
                .when(spiedFileRepository).saveAll(any());

        String newB = CONTENT_B + "\n// 这一版不该落库\n";
        assertThrows(DataIntegrityViolationException.class,
                () -> store.applyRetriedFiles(taskId, List.of(PATH_B),
                        List.of(FileRetryFixtures.artifact(PATH_B, newB, "MODIFY"))),
                "写库失败必须抛出去，绝不能吞掉后返回一个'更新了 1 个'的报告");

        Map<String, Row> after = snapshot(taskId);
        assertEquals(baseline.keySet(), after.keySet());
        for (String path : baseline.keySet()) {
            assertRowUnchanged(baseline.get(path), after.get(path), path + " 在写库失败后");
        }
    }

    // ==================== 脚手架 ====================

    private List<PlatformGenCoordinator.GenArtifact> threeFiles() {
        return List.of(
                FileRetryFixtures.artifact(PATH_A, CONTENT_A, "CREATE"),
                FileRetryFixtures.artifact(PATH_B, CONTENT_B, "MODIFY"),
                FileRetryFixtures.artifact(PATH_C, CONTENT_C, "CREATE"));
    }

    /** 一行产物的"四列"快照（H1 要核对的正是这四列 + 身份列）。 */
    private record Row(Long id, String content, String sha256, String changeHint, Instant createdAt) {
    }

    private Map<String, Row> snapshot(Long taskId) {
        Map<String, Row> out = new LinkedHashMap<>();
        for (CodeGenFile row : fileRepository.findByTaskIdOrderByFilePathAsc(taskId)) {
            out.put(row.getFilePath(), new Row(row.getId(), row.getContent(), row.getSha256(),
                    row.getChangeHint(), row.getCreatedAt()));
        }
        return out;
    }

    private void assertRowUnchanged(Row before, Row after, String what) {
        assertNotNull(after, what + "：这一行消失了");
        assertEquals(before.content, after.content, what + "：content 被改了");
        assertEquals(before.sha256, after.sha256, what + "：sha256 被改了");
        assertEquals(before.changeHint, after.changeHint, what + "：change_hint 被改了");
        assertEquals(before.createdAt, after.createdAt,
                what + "：created_at 被改了（写回原值同样会改它，等于留下'动过'的痕迹）");
    }

    private CodeGenFile byPath(List<CodeGenFile> rows, String path) {
        return rows.stream().filter(r -> path.equals(r.getFilePath())).findFirst()
                .orElseThrow(() -> new AssertionError("找不到路径：" + path));
    }
}
