package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.codegen.MrReviewNotePageVO;
import com.bank.aird.dto.codegen.MrReviewNoteSyncVO;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.MrReviewNote;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.User;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RepoType;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.MrReviewNoteRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.UserRepository;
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
import org.springframework.transaction.PlatformTransactionManager;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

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
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private GitLabSyncService gitLabSyncService;
    @Autowired
    private PlatformTransactionManager transactionManager;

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
                    "并发下必须仍是 3 行：先查后写 + 唯一键 + 撞键重试，不该是 6 行，也不该是 0 行");
            // 每条 note 整体只被插入一次
            assertEquals(3, accepted.stream().mapToInt(MrReviewNoteSyncVO::inserted).sum(),
                    "每条 note 恰好插入一次（谁先谁后由调度决定，两种顺序都满足）");
            if (rejected.isEmpty()) {
                // 后到的一方（或重试后的那一批）看到的已是同样的数据 → 一次 update 都不该发生
                assertEquals(0, accepted.stream().mapToInt(MrReviewNoteSyncVO::updated).sum(),
                        "收敛之后不该有 update（AC9 的同一口径）");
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

    /**
     * 造一个"另一个部署实例"的 service：依赖全部相同、状态互不共享。
     *
     * <p>撤锁之后两个实例与一个实例在行为上等价（这正是撤锁的依据：QA 的 M9 证明锁不改变
     * 任何可观察结果）。保留这条"跨实例形态"的用例是为了让"两台机器同时点同步"这个
     * 部署场景在用例名下仍被显式覆盖，且它断言的侧重与单实例那条不同（见方法注释）。</p>
     */
    private MrReviewNoteService anotherInstance() {
        return new MrReviewNoteService(noteRepository, repoRepository, codeGenTaskRepository,
                userRepository, gitLabSyncService, idGenerator, transactionManager);
    }

    @Test
    @DisplayName("跨实例并发（两个 service 实例，锁表互不可见）：重试让它静默收敛，不出现 409")
    void crossInstanceConcurrentSyncsConverge() throws Exception {
        gitLabApiClient.simulateMockDiscussions(PROJECT_ID, MR_IID, discussions(3, "跨实例"));
        Long otherTask = createTask(MR_IID).getId();
        MrReviewNoteService instanceA = anotherInstance();
        MrReviewNoteService instanceB = anotherInstance();

        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<MrReviewNoteSyncVO> a = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return instanceA.syncForTask(taskId);
            });
            Future<MrReviewNoteSyncVO> b = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return instanceB.syncForTask(otherTask);
            });

            List<MrReviewNoteSyncVO> accepted = new ArrayList<>();
            List<Throwable> rejected = new ArrayList<>();
            for (Future<MrReviewNoteSyncVO> future : List.of(a, b)) {
                try {
                    accepted.add(future.get(60, TimeUnit.SECONDS));
                } catch (ExecutionException e) {
                    rejected.add(e.getCause());
                }
            }

            // ① 不出现 409：跨实例撞键由"整批重试一次"吸收，用户看到的是成功
            assertTrue(rejected.isEmpty(),
                    "跨实例并发不该被拒——重试应当把它吸收成一次成功（AC9 要的正是这个）。实际失败："
                            + rejected.stream().map(Throwable::getMessage).toList());
            // ② 行数正确、无重复
            assertEquals(3, noteRepository.countByRepoIdAndMrIid(repo.getId(), 7),
                    "两边各插一遍就会是 6 行 —— 唯一键 + 整批重试必须把它压回 3");
            // ③ 每条恰好插入一次
            assertEquals(3, accepted.stream().mapToInt(MrReviewNoteSyncVO::inserted).sum());
            // ④ 后到的一方看到的是同样的数据 → 一次 update 都不该发生
            assertEquals(0, accepted.stream().mapToInt(MrReviewNoteSyncVO::updated).sum());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("确定性撞键：find 与 insert 之间被别的实例抢先插入 → 整批重试一次后成功（不抛 409）")
    void collisionOnInsertIsRetriedOnceInsteadOfFailing() {
        gitLabApiClient.simulateMockDiscussions(PROJECT_ID, MR_IID, discussions(2, "抢插"));

        // 用一个手写 JDK 动态代理包住仓库：在"查到没有"之后、服务真正 insert 之前，
        // 把同一条意见从<b>库外</b>写进去（jdbcTemplate 自动提交 = 另一个事务，
        // 等价另一个实例刚提交）。这样唯一键冲突是<b>必然发生</b>的，不依赖线程调度 ——
        // 锁在这条用例里根本没参与，验的就是重试那层。
        //
        // 为什么不用 Mockito.spy：@SpringBootTest 注册的 SpringBootMockResolver 在
        // `spy(springDataProxy)` 上会抛 "Failed to unwrap proxied object"（Spring Data 的
        // 仓库本身就是 JDK 代理）。JDK 代理手工委托反而更直白，也不引入 Mockito 的隐式行为。
        AtomicBoolean armed = new AtomicBoolean(true);
        MrReviewNoteRepository racing = (MrReviewNoteRepository) java.lang.reflect.Proxy.newProxyInstance(
                MrReviewNoteRepository.class.getClassLoader(),
                new Class<?>[]{MrReviewNoteRepository.class},
                (proxy, method, args) -> {
                    Object real;
                    try {
                        real = method.invoke(noteRepository, args);
                    } catch (java.lang.reflect.InvocationTargetException wrapped) {
                        // 原样抛出让调用方看到真实类型（DIVE 必须还是 DIVE，Spring 的异常翻译依赖它）
                        throw wrapped.getCause();
                    }
                    if ("findFirstByRepoIdAndGitlabNoteId".equals(method.getName())
                            && real instanceof java.util.Optional<?> hit && hit.isEmpty()
                            && armed.compareAndSet(true, false)) {
                        insertCompetingRow((Long) args[0], (Long) args[1]);
                    }
                    return real;
                });

        MrReviewNoteService racingService = new MrReviewNoteService(racing, repoRepository,
                codeGenTaskRepository, userRepository, gitLabSyncService, idGenerator, transactionManager);

        // 挂一个 appender：这条用例的价值有一半在"重试分支真的被执行了"，
        // 光看返回值分不出"没撞键"和"撞了但重试救回来"。
        ch.qos.logback.classic.Logger serviceLogger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(MrReviewNoteService.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        serviceLogger.addAppender(appender);

        MrReviewNoteSyncVO result;
        try {
            result = racingService.syncForTask(taskId);
        } finally {
            serviceLogger.detachAppender(appender);
        }

        assertTrue(appender.list.stream()
                        .anyMatch(event -> event.getFormattedMessage().contains("整批重试一次")),
                "日志里没有「整批重试一次」= 重试分支没被执行，这条用例就没在验它要验的东西");
        assertEquals(2, result.fetched());
        assertEquals(1, result.inserted(), "被抢先插入的那条不再新插，另一条正常插入");
        assertEquals(1, result.updated(), "抢先插入的那条以 update 收场（来源 WEBHOOK → MANUAL_SYNC）");
        assertEquals(2, noteRepository.countByRepoIdAndMrIid(repo.getId(), 7), "不留重复行");
    }

    /**
     * 写一行"别的实例已经提交"的意见，<b>必须走独立连接</b>。
     *
     * <p><b>为什么不能用 jdbcTemplate</b>（第一版就是这么写的，结果用例自己失效了）：
     * {@code JdbcTemplate} 取的是 {@code DataSourceUtils.getConnection()} —— 它会返回
     * <b>当前线程绑定的那条连接</b>，而此时本线程正处在 {@code writeInTx} 的
     * {@code REQUIRES_NEW} 事务里。于是这行"竞争数据"成了同一事务的一部分：
     * 冲突照样触发（H2 在同一连接上也能看到唯一键冲突），但**重试时它已经被一起回滚掉了**，
     * 第二次"先查后写"什么也查不到，直接又插一遍 —— 我第一版断言 inserted=1 却得到 2，
     * 就是这么来的。用例表面在验重试，实际验的是"回滚后的重新插入"。
     *
     * <p>所以这里显式拿一条<b>池里的独立连接</b>并自动提交，等价"另一个实例刚 commit 完"。
     */
    private void insertCompetingRow(Long repoId, Long noteId) {
        Instant now = Instant.now();
        String sql = "insert into mr_review_note (id, repo_id, mr_iid, gitlab_note_id, discussion_id,"
                + " note_type, file_path, line_number, author_username, author_is_platform_user, body,"
                + " resolved, source, gitlab_created_at, gitlab_updated_at, fetched_at, created_at, updated_at)"
                + " values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (java.sql.Connection connection = jdbcTemplate.getDataSource().getConnection()) {
            connection.setAutoCommit(true);
            try (java.sql.PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, idGenerator.nextId());
                statement.setLong(2, repoId);
                statement.setInt(3, 7);
                statement.setLong(4, noteId);
                statement.setString(5, "d-competing");
                statement.setString(6, "DIFF_NOTE");
                statement.setString(7, "src/main/java/com/bank/order/pay/PayService.java");
                statement.setInt(8, 10);
                statement.setString(9, "other.dev");
                statement.setBoolean(10, false);
                statement.setString(11, "别的实例先写入的正文");
                statement.setBoolean(12, false);
                statement.setString(13, "WEBHOOK");
                statement.setTimestamp(14, Timestamp.from(now));
                statement.setTimestamp(15, Timestamp.from(now));
                statement.setTimestamp(16, Timestamp.from(now));
                statement.setTimestamp(17, Timestamp.from(now));
                statement.setTimestamp(18, Timestamp.from(now));
                statement.executeUpdate();
            }
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException("竞争行写入失败：" + e.getMessage(), e);
        }
    }

    /**
     * <b>这条只守「措辞」，不是「不泄露」的守卫</b>（QA 的提醒，2026-12-01）。
     *
     * <p>它检查的是常量字符串本身长什么样，对<b>抛出处</b>永远无感——
     * 有人把 throw 改成 {@code conflict(SYNC_BUSY_MESSAGE + rootMessage(again))}，这条照样绿。
     * 真正的守卫是 {@code MrReviewNoteNoLeakContractTest.conflictThrowSitesAreBareConstants}
     * （判据为"实参必须是裸常量"，并自带守卫自检）。两条分工：这里管文案好不好读，
     * 那里管结构上泄露不了。</p>
     */
    @Test
    @DisplayName("并发被拒的文案措辞：不含表名 / 约束名 / 内部 id（结构上的守卫在 NoLeakContractTest）")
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

    @Test
    @DisplayName("作者是平台登记的 GitLab 账号 → author_is_platform_user=true（该字段只作展示，不参与授权）")
    void platformAuthorIsFlagged() {
        // 用一个本次运行独有的账号名，保证 true 只能来自这一行用户（而不是库里别人的映射）
        String gitLabUsername = "note-author-" + System.nanoTime();
        User author = new User();
        author.setId(idGenerator.nextId());
        author.setUsername("mr-note-user-" + System.nanoTime());
        author.setPasswordHash("not-a-real-hash");
        author.setName("李评审");
        author.setRole("DEVELOPER");
        author.setGitAccountRef(gitLabUsername);
        author.setActive(true);
        author.setCreatedAt(Instant.now());
        author.setUpdatedAt(Instant.now());
        userRepository.save(author);
        try {
            gitLabApiClient.simulateMockDiscussions(PROJECT_ID, MR_IID,
                    List.of(oneNoteDiscussion(960L, "平台用户写的意见", gitLabUsername)));

            mrReviewNoteService.syncForTask(taskId);

            MrReviewNote stored = noteRepository
                    .findFirstByRepoIdAndGitlabNoteId(repo.getId(), 960L).orElseThrow();
            assertTrue(Boolean.TRUE.equals(stored.getAuthorIsPlatformUser()),
                    "作者在 users.git_account_ref 里能对上 → 必须标 true，否则页面会对着平台用户显示"
                            + "「该账号未在平台登记」");
            assertEquals(gitLabUsername, stored.getAuthorUsername(), "标记改了也不能改作者名本身");
        } finally {
            userRepository.deleteById(author.getId());
        }
    }

    /** 造一条指定作者的行内意见。 */
    private JsonNode oneNoteDiscussion(long noteId, String body, String authorUsername) {
        ObjectNode note = mapper.createObjectNode();
        note.put("id", noteId);
        note.put("body", body);
        note.putObject("author").put("username", authorUsername);
        note.put("created_at", "2024-05-06T09:12:31.000Z");
        note.put("updated_at", "2024-05-06T09:12:31.000Z");
        note.put("system", false);
        note.put("resolvable", true);
        note.put("resolved", false);
        ObjectNode position = note.putObject("position");
        position.put("old_path", "src/main/java/com/bank/order/pay/PayService.java");
        position.put("new_path", "src/main/java/com/bank/order/pay/PayService.java");
        position.put("new_line", 20);
        ObjectNode discussion = mapper.createObjectNode();
        discussion.put("id", "d" + noteId);
        discussion.putArray("notes").add(note);
        return discussion;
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
