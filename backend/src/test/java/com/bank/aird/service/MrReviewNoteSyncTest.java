package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.codegen.MrReviewNotePageVO;
import com.bank.aird.dto.codegen.MrReviewNoteSyncVO;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.MrReviewNote;
import com.bank.aird.entity.Repo;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RepoType;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.MrReviewNoteRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.service.repo.RepoService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 【同步一次】的服务层判据：AC9（幂等）/ AC10（刷新）/ AC11（失败不写半截）/ AC20（250 条分页）。
 *
 * <p><b>为什么这些用例在服务层而不是 HTTP 层</b>：这里断言的是<b>计数与库内状态</b>
 * （inserted/updated 各是几、body 有没有被刷新、行数有没有变），HTTP 层只多一层序列化。
 * HTTP 层的判据（403/409/响应体不含 syncedAt）在 {@code MrReviewNoteApiTest} 里。</p>
 *
 * <p><b>本版不做 60s 限流</b>：AC9 明确要求"紧接着再同步一次"必须成功并返回
 * {@code inserted=0, updated=0}。若加了限流，第二次会拿到 429，两条 AC 直接互斥（设计 §八-2）。</p>
 */
@SpringBootTest
class MrReviewNoteSyncTest {

    private static final String PROJECT_ID = "9900";
    private static final String MR_IID = "7";

    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    private MrReviewNoteService mrReviewNoteService;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private MrReviewNoteRepository noteRepository;
    @Autowired
    private IdGenerator idGenerator;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Repo repo;
    private Long taskId;

    @BeforeEach
    void setUp() {
        cleanProject();
        gitLabApiClient.resetMock();
        repo = repoService.create(new RepoCreateRequest("评审意见同步仓库", "mr-note-sync-" + System.nanoTime(),
                "http://gitlab.intra/order/order-backend", PROJECT_ID, "main", "订单域后端服务",
                "Java17/SpringBoot3", RepoType.BACKEND, "TOKEN", null, null));
        taskId = createTask(MR_IID).getId();
    }

    @Test
    @DisplayName("AC9 mock 3 条 → 新增 3 行且 source=MANUAL_SYNC；紧接着再同步 → inserted=0/updated=0、行数恒为 3")
    void syncIsIdempotent() {
        gitLabApiClient.simulateMockDiscussions(PROJECT_ID, MR_IID, discussions(3, "第一版"));

        MrReviewNoteSyncVO first = mrReviewNoteService.syncForTask(taskId);

        assertEquals(3, first.fetched());
        assertEquals(3, first.inserted());
        assertEquals(0, first.updated());
        assertEquals(0, first.skippedSystem());
        assertEquals(0, first.failed());
        assertNotNull(first.syncedAt(), "成功回执必须带 syncedAt —— 页面靠它区分「同步成功」与「同步失败」");
        assertEquals(3, noteRepository.countByRepoIdAndMrIid(repo.getId(), 7));
        MrReviewNote any = noteRepository.findFirstByRepoIdAndGitlabNoteId(repo.getId(), 900L).orElseThrow();
        assertEquals(MrReviewNote.SOURCE_MANUAL_SYNC, any.getSource(),
                "手工同步进来的行要标 MANUAL_SYNC，否则 US4「这条是自动收到的还是人工补齐的」答不上来");
        assertEquals(Integer.valueOf(7), any.getMrIid());

        MrReviewNoteSyncVO second = mrReviewNoteService.syncForTask(taskId);

        assertEquals(3, second.fetched(), "拉到的还是 3 条");
        assertEquals(0, second.inserted(), "不许新增行");
        assertEquals(0, second.updated(), "没有任何变化就不写库、也不计数 —— 否则「再点一次」看起来像改了 3 条");
        assertEquals(3, noteRepository.countByRepoIdAndMrIid(repo.getId(), 7));
    }

    @Test
    @DisplayName("AC10 GitLab 侧改过正文（updated_at 变化）→ 库内 body 刷新，行数不变")
    void changedBodyIsRefreshed() {
        gitLabApiClient.simulateMockDiscussions(PROJECT_ID, MR_IID, discussions(2, "第一版"));
        mrReviewNoteService.syncForTask(taskId);

        // 注意：只改 body 而 updated_at 不变，<b>不该</b>触发刷新——GitLab 编辑正文必然同时推进
        // updated_at，若用 body 差异当判据，就变成"平台自己判断内容有没有变"，那是两套真相。
        gitLabApiClient.simulateMockDiscussions(PROJECT_ID, MR_IID,
                discussions(2, "第二版", "2024-05-07T08:30:02.000Z"));
        MrReviewNoteSyncVO second = mrReviewNoteService.syncForTask(taskId);

        assertEquals(2, second.fetched());
        assertEquals(0, second.inserted(), "同一批 note id，不许新增行");
        assertEquals(2, second.updated(), "gitlab_updated_at 变了 → 必刷 body/file_path/line_number/resolved");
        assertEquals(2, noteRepository.countByRepoIdAndMrIid(repo.getId(), 7));
        assertEquals("第二版 意见 0", noteRepository
                .findFirstByRepoIdAndGitlabNoteId(repo.getId(), 900L).orElseThrow().getBody());
    }

    @Test
    @DisplayName("AC11 拉取失败 → 抛业务错误、行数与同步前完全一致（无半截写入）")
    void pullFailureWritesNothing() {
        gitLabApiClient.simulateMockDiscussions(PROJECT_ID, MR_IID, discussions(2, "第一版"));
        mrReviewNoteService.syncForTask(taskId);
        long before = noteRepository.countByRepoIdAndMrIid(repo.getId(), 7);

        gitLabApiClient.simulateMockDiscussionsFailure(PROJECT_ID, MR_IID, "模拟 GitLab 500");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> mrReviewNoteService.syncForTask(taskId));

        assertEquals(502, ex.getCode(), "上游不可用不是「参数错了」，502/503 才能让页面说「拉取失败」而不是「请求不合法」");
        assertEquals(before, noteRepository.countByRepoIdAndMrIid(repo.getId(), 7),
                "拉失败时一条都不能写：「先拉完再写」+ 事务回滚是双重保证");
    }

    @Test
    @DisplayName("AC20 mock 250 条（per_page=100）→ 落库 250 行，不漏不重")
    void twoHundredFiftyNotesAllLanded() {
        gitLabApiClient.simulateMockDiscussions(PROJECT_ID, MR_IID, discussions(250, "批量"));

        MrReviewNoteSyncVO result = mrReviewNoteService.syncForTask(taskId);

        assertEquals(250, result.fetched());
        assertEquals(250, result.inserted());
        assertEquals(250, noteRepository.countByRepoIdAndMrIid(repo.getId(), 7),
                "若这里是 100，说明翻页没生效（只拉了第一页）—— 而那次失败不会报任何错");
    }

    @Test
    @DisplayName("AC7 列表分组：行内与整体各归各的组，且计数按整个 MR 而不是当前页")
    void listGroupsDiffAndOverall() {
        gitLabApiClient.simulateMockDiscussions(PROJECT_ID, MR_IID, mixedDiscussions());
        mrReviewNoteService.syncForTask(taskId);

        MrReviewNotePageVO page = mrReviewNoteService.listForTask(taskId, 1, 10);

        assertEquals(3, page.total(), "总 M 是整个 MR 的口径");
        assertEquals(1, page.resolvedCount(), "只有一条 resolved=true（主语是 GitLab）");
        assertEquals("7", page.mrIid());
        assertEquals(2, page.diffNotes().size());
        assertEquals(1, page.overallNotes().size());
        assertEquals(MrReviewNote.SOURCE_MANUAL_SYNC, page.lastSource());
        assertNotNull(page.lastSyncedAt(), "「最近同步」是面板恒定显示的三项知情边界之一");

        MrReviewNotePageVO empty = mrReviewNoteService.listForTask(createTask("9").getId(), 1, 10);
        assertEquals(0, empty.total(), "另一个 MR 不受影响（关联键带 repoId+mrIid）");
    }

    @Test
    @DisplayName("AC14 任务没有 mrIid → 409，且只给一条出路文案（脏数据也走这里）")
    void missingMrIidIsConflict() {
        CodeGenTask noMr = createTask(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> mrReviewNoteService.syncForTask(noMr.getId()));
        assertEquals(409, ex.getCode(), "409 与 retry-files 同口径：状态冲突，不是参数错");

        CodeGenTask dirty = createTask("not-a-number");
        BusinessException dirtyEx = assertThrows(BusinessException.class,
                () -> mrReviewNoteService.syncForTask(dirty.getId()));
        assertEquals(409, dirtyEx.getCode(), "脏数据与「没有 MR」同出口：不新增第二种文案（设计 §八-6）");
        assertEquals(ex.getMessage(), dirtyEx.getMessage());
    }

    @Test
    @DisplayName("并发：两线程对齐同调 syncForTask → 不出 500、不重复行、每条恰好插入一次")
    void concurrentSyncsDoNotFailAndDoNotDuplicate() throws Exception {
        gitLabApiClient.simulateMockDiscussions(PROJECT_ID, MR_IID, discussions(3, "并发"));
        // 同一 MR 上两个任务（同一 (repoId, mrIid)，合法形态）。两个线程各同步一条，
        // 落到同一批 note 上 —— 这正是用户双击【同步一次】或两人同时点的形状。
        Long otherTask = createTask(MR_IID).getId();

        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<MrReviewNoteSyncVO> first = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return mrReviewNoteService.syncForTask(taskId);
            });
            Future<MrReviewNoteSyncVO> second = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return mrReviewNoteService.syncForTask(otherTask);
            });

            List<MrReviewNoteSyncVO> accepted = new ArrayList<>();
            List<Throwable> rejected = new ArrayList<>();
            for (Future<MrReviewNoteSyncVO> future : List.of(first, second)) {
                try {
                    accepted.add(future.get(60, TimeUnit.SECONDS));
                } catch (ExecutionException e) {
                    // 修复前这里拿到的是 DataIntegrityViolationException，对外 HTTP 500 + SQL 原文。
                    rejected.add(e.getCause());
                }
            }

            // ④ 至少一方成功
            assertFalse(accepted.isEmpty(), "两个同步全被拒了：串行化的意义是「排队」，不是「都别做」");
            // ② 行数正确、无重复
            assertEquals(3, noteRepository.countByRepoIdAndMrIid(repo.getId(), 7),
                    "并发下必须仍是 3 行：先查后写 + 唯一键 + 串行化，不该是 6 行，也不该是 0 行");
            // 每条 note 整体只被插入一次
            assertEquals(3, accepted.stream().mapToInt(MrReviewNoteSyncVO::inserted).sum(),
                    "每条 note 恰好插入一次（谁先谁后由调度决定，两种顺序都满足）");
            if (rejected.isEmpty()) {
                // 同一 JVM 内被锁串行化后，第二个看到的已是同样的数据 → 一次 update 都不该发生
                assertEquals(0, accepted.stream().mapToInt(MrReviewNoteSyncVO::updated).sum(),
                        "串行化之后不该有 update（AC9 的同一口径）");
            }
            // ③ 被拒的必须是 409，且文案不含任何库内部字样
            for (Throwable failure : rejected) {
                assertTrue(failure instanceof BusinessException,
                        "被拒的必须是业务错误，不能是 DataIntegrityViolationException 之类：" + failure);
                assertEquals(409, ((BusinessException) failure).getCode(), "被拒 = 409，不是 500：" + failure);
                assertNoInternalDetail(failure.getMessage());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("并发被拒的唯一文案：不含表名 / 约束名 / 内部 id（QA 看到的 500 文案把这些全泄了）")
    void busyMessageLeaksNoInternalDetail() {
        assertNoInternalDetail(MrReviewNoteService.SYNC_BUSY_MESSAGE);
        assertTrue(MrReviewNoteService.SYNC_BUSY_MESSAGE.contains("正在同步中"),
                "文案要说清「现在怎么回事」，否则用户只会反复点：" + MrReviewNoteService.SYNC_BUSY_MESSAGE);
    }

    /** 用户可见的错误文案里，这些字样一个都不许出现。 */
    private void assertNoInternalDetail(String message) {
        String text = message == null ? "" : message;
        for (String leaked : List.of("mr_review_note", "uk_mr_review_note_gitlab", "public.",
                "Unique index", "constraint", "SQL", "H2", "JdbcSQLIntegrityConstraintViolationException")) {
            assertFalse(text.contains(leaked),
                    "错误文案里出现了库内部字样「" + leaked + "」：" + text);
        }
    }

    // ==================== 脚手架 ====================

    private List<JsonNode> discussions(int count, String gen) {
        return discussions(count, gen, "2024-05-06T09:12:31.000Z");
    }

    private List<JsonNode> discussions(int count, String gen, String updatedAt) {
        List<JsonNode> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ObjectNode note = mapper.createObjectNode();
            note.put("id", 900 + i);
            note.put("body", gen + " 意见 " + i);
            note.putObject("author").put("username", "reviewer.li");
            note.put("created_at", "2024-05-06T09:12:31.000Z");
            note.put("updated_at", updatedAt);
            note.put("system", false);
            note.put("resolvable", true);
            note.put("resolved", false);
            ObjectNode position = note.putObject("position");
            position.put("old_path", "src/main/java/com/bank/order/pay/PayService.java");
            position.put("new_path", "src/main/java/com/bank/order/pay/PayService.java");
            position.put("new_line", 10 + i);

            ObjectNode discussion = mapper.createObjectNode();
            discussion.put("id", "d" + i);
            discussion.putArray("notes").add(note);
            list.add(discussion);
        }
        return list;
    }

    /** 两条行内（其中一条已解决）+ 一条整体评论。 */
    private List<JsonNode> mixedDiscussions() {
        List<JsonNode> list = discussions(2, "行内");
        ObjectNode overallNote = mapper.createObjectNode();
        overallNote.put("id", 999L);
        overallNote.put("body", "整体方向不对，别按这个改。");
        overallNote.putObject("author").put("username", "arch.zhang");
        overallNote.put("created_at", "2024-05-06T10:00:00.000Z");
        overallNote.put("updated_at", "2024-05-06T10:00:00.000Z");
        overallNote.put("resolvable", false);
        ObjectNode discussion = mapper.createObjectNode();
        discussion.put("id", "d-overall");
        discussion.putArray("notes").add(overallNote);
        list.add(discussion);

        // 把第一条置为已解决：resolvedCount 只应数它
        ((ObjectNode) list.get(0).path("notes").get(0)).put("resolved", true);
        return list;
    }

    private CodeGenTask createTask(String mrIid) {
        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(1L);
        task.setRepoId(repo.getId());
        task.setMode(CodeGenMode.PLATFORM);
        task.setStatus(CodeGenStatus.GENERATED);
        task.setBranchName("feature/mr-note-sync-" + System.nanoTime());
        task.setMrIid(mrIid);
        task.setGitlabVerified(false);
        task.setRetryRound(0);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        return codeGenTaskRepository.save(task);
    }

    private void cleanProject() {
        List<Long> stale = jdbcTemplate.queryForList(
                "select id from repo where project_id = ?", Long.class, PROJECT_ID);
        for (Long repoId : stale) {
            jdbcTemplate.update("delete from mr_review_note where repo_id = ?", repoId);
            jdbcTemplate.update("delete from code_gen_task where repo_id = ?", repoId);
            jdbcTemplate.update("delete from repo where id = ?", repoId);
        }
        assertTrue(repoRepository.findFirstByProjectId(PROJECT_ID).isEmpty());
    }
}
