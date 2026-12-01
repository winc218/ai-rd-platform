package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.codegen.MrReviewNotePageVO;
import com.bank.aird.dto.codegen.MrReviewNoteSyncVO;
import com.bank.aird.dto.codegen.MrReviewNoteVO;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.MrReviewNote;
import com.bank.aird.entity.Repo;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.MrReviewNoteRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * MR 评审意见镜像服务（P0-3 第一段：<b>只做「看见」</b>）。
 *
 * <h3>本类做的三件事</h3>
 * <ol>
 *   <li>webhook 到达 → 解析 → 幂等落库（{@link #ingestFromWebhook}）；</li>
 *   <li>人工【同步一次】→ 拉全量 → 幂等落库（{@link #syncForTask}）；</li>
 *   <li>读列表（{@link #listForTask}）。</li>
 * </ol>
 *
 * <h3>本类<b>不</b>做的事（PRD §一 非目标）</h3>
 * <p>不改代码、不回复评论、不把意见标记为已解决、不向 GitLab 写任何东西、不新增任务状态。
 * 「已解决」只从 GitLab 照抄，平台没有判据，也不该有。</p>
 *
 * <h3>出口纪律（除 token 校验失败外，与平台无关的情况一律 200 + WARN + 不落库）</h3>
 * <table border="1">
 *   <caption>webhook 分支的四种"与我无关"</caption>
 *   <tr><td>{@code noteable_type != MergeRequest}</td><td>ignored=NOT_MERGE_REQUEST_NOTE</td></tr>
 *   <tr><td>{@code system == true}</td><td>ignored=SYSTEM_NOTE</td></tr>
 *   <tr><td>缺 note id / 缺 MR iid / 缺正文 / 时间不可解析</td><td>ignored=MALFORMED</td></tr>
 *   <tr><td>project 映射不到仓库</td><td>ignored=UNKNOWN_PROJECT</td></tr>
 * </table>
 * <p>为什么不返 4xx：GitLab 对非 2xx 会重试，连续失败可能<b>自动禁用 hook</b>——
 * 一次"这条 Issue 评论与我无关"就把整个集成搞停，代价远大于收益（PRD P0-2）。</p>
 *
 * <p><b>{@link #ingestFromWebhook} 永不抛 {@link BusinessException}</b>（上面四种"与我无关"全部走
 * ignored）；只有真正的存储故障会向上抛——那不是 4xx，且必须让 GitLab 重投，静默吞掉等于永久丢意见。
 * <b>{@link #syncForTask} 是人对界面的操作，出口不同</b>：任务不存在 404、没有 MR 409、
 * 持续并发争用 409，其余上游失败由客户端抛 502/503。两者别混着读。</p>
 */
@Service
public class MrReviewNoteService {

    private static final Logger log = LoggerFactory.getLogger(MrReviewNoteService.class);

    /** 与自己无关：不是 MR 上的评论（Issue / Commit / Snippet）。 */
    public static final String IGNORED_NOT_MERGE_REQUEST_NOTE = "NOT_MERGE_REQUEST_NOTE";
    /** 与自己无关：系统消息（"added 1 commit" / "changed the description"）。 */
    public static final String IGNORED_SYSTEM_NOTE = "SYSTEM_NOTE";
    /** 与自己无关：结构不可用（缺 note id / MR iid / 正文 / 时间不可解析）。 */
    public static final String IGNORED_MALFORMED = "MALFORMED";
    /** 与自己无关：project.id 映射不到任何平台仓库（没有页面能展示它）。 */
    public static final String IGNORED_UNKNOWN_PROJECT = "UNKNOWN_PROJECT";

    /**
     * 任务没有可用 mrIid 时的<b>唯一</b>文案（409）。
     *
     * <p>「任务上 mrIid 为空」与「mrIid 是脏数据（VARCHAR 里不是数字）」走同一个出口：
     * 对用户来说两件事的出路一样（都得先把 MR 建出来再看意见），
     * 新增第二种文案只会让人以为要联系运维改库（设计 §八-6 已接受这个取舍）。</p>
     */
    static final String NO_MR_MESSAGE = "该任务还没有关联 MR。MR 建好后可点【同步一次】。";

    /** 单页上限：面板一次最多 200 条，防"size=100000"这类入参把整表拉进内存。 */
    private static final int MAX_PAGE_SIZE = 200;

    /**
     * 同一 MR 并发同步时后来者最多等多久。
     *
     * <p>5 秒是"够一次正常同步收完（拉取 + 写 250 行）+ 又不会被用户当成卡死"的量级，
     * 与既有 {@code GitLabApiClient} 的读超时同数量级。超时即 409，不排队。</p>
     */
    private static final long SYNC_LOCK_WAIT_SECONDS = 5L;

    /**
     * 并发/争用时对外的<b>唯一</b>文案（409）。
     *
     * <p><b>不含任何表名、约束名、列名、内部 id</b>：这几个词一个都不能进用户视野
     * （QA 在并发探针里看到的 500 文案把这些全泄了）。要改这句话，
     * {@code MrReviewNoteSyncTest} 会逐词断言。</p>
     */
    static final String SYNC_BUSY_MESSAGE = "该 MR 正在同步中，请稍后再试。";

    private final MrReviewNoteRepository noteRepository;
    private final RepoRepository repoRepository;
    private final CodeGenTaskRepository taskRepository;
    private final UserRepository userRepository;
    private final GitLabSyncService gitLabSyncService;
    private final IdGenerator idGenerator;

    /**
     * 批量写入专用事务（<b>REQUIRES_NEW</b>）。
     *
     * <p>为什么不用 {@code @Transactional} 标在 {@link #syncForTask} 上：那样"撞唯一键"会把
     * 外层事务直接标成 rollback-only，catch 里的回查 + 转 update 全部失效——这正是 QA 并发探针
     * 打出 500 的那条路径。拆成独立事务后，撞键 = 这一批干净回滚，可以整批重来一次。</p>
     *
     * <p>为什么 REQUIRES_NEW 而不是 REQUIRED：拉取（网络）在事务外完成，写入必须是<b>一段自己
     * 说了算</b>的事务；REQUIRED 会挂到调用方（例如某个被 {@code @Transactional} 包住的入口）上，
     * 那时重试拿不到干净的会话，重试也就形同虚设。</p>
     */
    private final TransactionTemplate writeTx;

    /**
     * 同步串行化锁表，键 = {@code repoId:mrIid}。
     *
     * <p>只保护<b>同一仓库的同一个 MR</b>：不同 MR 的同步互不影响（没有理由让两个仓库排队）。
     * 进程内锁挡不住跨实例并发，那条由事务外层的 {@link DataIntegrityViolationException}
     * 兜底转 409。</p>
     */
    private final Map<String, SyncLock> syncLocks = new ConcurrentHashMap<>();

    public MrReviewNoteService(MrReviewNoteRepository noteRepository,
                               RepoRepository repoRepository,
                               CodeGenTaskRepository taskRepository,
                               UserRepository userRepository,
                               GitLabSyncService gitLabSyncService,
                               IdGenerator idGenerator,
                               PlatformTransactionManager transactionManager) {
        this.noteRepository = noteRepository;
        this.repoRepository = repoRepository;
        this.taskRepository = taskRepository;
        this.userRepository = userRepository;
        this.gitLabSyncService = gitLabSyncService;
        this.idGenerator = idGenerator;
        this.writeTx = new TransactionTemplate(transactionManager);
        this.writeTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * webhook 落库结果。
     *
     * @param stored   本次<b>认下来</b>的条数（0 或 1；"与我无关"时 0）
     * @param inserted 新插入行数
     * @param updated  有变化并刷新了的行数（无变化的重复投递为 0，见 AC2）
     * @param ignored  与自己无关的原因（{@code null} = 正常处理）
     */
    public record IngestResult(int stored, int inserted, int updated, String ignored) {
    }

    // ==================== 路径一：webhook ====================

    /**
     * 处理一条 GitLab <b>note</b> 事件（{@code object_kind == "note"}）。
     *
     * <p><b>MR iid 的取值顺序是合并请求的 iid，不是 note 的 iid</b>：
     * {@code merge_request.iid} → {@code object_attributes.noteable_iid} → 都没有则 {@code MALFORMED}。
     * 绝不能复用 {@code GitLabMrWebhookController.resolveMrIid}——它读的是
     * {@code object_attributes.iid}，而在 note 事件里那是<b>这条 note 自己的 iid</b>。
     * 复用的后果是把意见静默挂到错误的 MR 上：不报错、不告警，页面上看起来一切正常（设计 §八-4）。</p>
     *
     * <p><b>project 映射不到仓库时不抛 404</b>（不像 approval 分支的 {@code resolveRepoId}）：
     * AC6 要求 200 + WARN + 0 行。</p>
     *
     * @param payload webhook 请求体（可为 null）
     * @return 落库结果；"与我无关"时 {@code stored=0} 且 {@code ignored} 说明原因
     */
    public IngestResult ingestFromWebhook(Map<String, Object> payload) {
        Map<String, Object> body = payload == null ? Map.of() : payload;
        AuthorIndex authors = new AuthorIndex();
        Map<String, Object> attrs = mapOf(body.get("object_attributes"));
        if (attrs.isEmpty()) {
            return ignore(IGNORED_MALFORMED, "缺 object_attributes", null, null);
        }
        String noteableType = str(attrs.get("noteable_type"));
        if (!"MergeRequest".equals(noteableType)) {
            return ignore(IGNORED_NOT_MERGE_REQUEST_NOTE,
                    "noteable_type=" + (noteableType == null ? "<空>" : noteableType), null, null);
        }
        if (isTrue(attrs.get("system"))) {
            return ignore(IGNORED_SYSTEM_NOTE, "系统消息不是人写的意见", null, null);
        }
        Long gitlabNoteId = longOf(attrs.get("id"));
        Integer mrIid = noteMrIid(body, attrs);
        if (gitlabNoteId == null || mrIid == null) {
            return ignore(IGNORED_MALFORMED,
                    "缺 note id 或 MR iid（note id=" + gitlabNoteId + "，mrIid=" + mrIid + "）", mrIid, gitlabNoteId);
        }
        Long projectId = projectIdOf(body);
        if (projectId == null) {
            return ignore(IGNORED_MALFORMED, "缺 project.id", mrIid, gitlabNoteId);
        }
        Repo repo = repoRepository.findFirstByProjectId(String.valueOf(projectId)).orElse(null);
        if (repo == null) {
            // 没有页面能展示它：落库只会留下一行谁也看不见的数据（AC6）。
            return ignore(IGNORED_UNKNOWN_PROJECT, "project.id=" + projectId + " 未映射到平台仓库", mrIid, gitlabNoteId);
        }
        String author = noteAuthor(body, attrs);
        if (author == null) {
            return ignore(IGNORED_MALFORMED, "缺 user.username", mrIid, gitlabNoteId);
        }
        // 正文两个字段名都认：webhook 事件用 `note`，REST 的 discussions 用 `body`。
        // 只认 `note` 会让"客户端把 payload 转手给 REST 形状"这类情况整条丢掉，
        // 而 REST 侧只认 `body` 又会把同一条落成空正文——两条路两个结论（QA 报的口径分叉）。
        String text = str(attrs.get("note"));
        if (text == null) {
            text = str(attrs.get("body"));
        }
        if (text == null) {
            return ignore(IGNORED_MALFORMED, "缺正文（note / body 两个字段都没有内容）", mrIid, gitlabNoteId);
        }
        Instant createdAt = GitLabApiClient.parseGitLabTime(str(attrs.get("created_at")));
        Instant updatedAt = GitLabApiClient.parseGitLabTime(str(attrs.get("updated_at")));
        if (createdAt == null) {
            createdAt = updatedAt;
        }
        if (updatedAt == null) {
            updatedAt = createdAt;
        }
        if (createdAt == null) {
            // 时间列 NOT NULL。猜一个 now() 会让"平台第一次看见它"和"GitLab 侧什么时候写的"
            // 混成同一个数，而这两个数正是 US4 审计口径的全部内容。
            return ignore(IGNORED_MALFORMED, "created_at/updated_at 缺失或不可解析", mrIid, gitlabNoteId);
        }

        MrReviewNote incoming = new MrReviewNote();
        incoming.setRepoId(repo.getId());
        incoming.setMrIid(mrIid);
        incoming.setGitlabNoteId(gitlabNoteId);
        incoming.setDiscussionId(str(attrs.get("discussion_id")));
        Map<String, Object> position = mapOf(attrs.get("position"));
        String newPath = str(position.get("new_path"));
        String oldPath = str(position.get("old_path"));
        boolean diffNote = newPath != null || oldPath != null;
        incoming.setNoteType(diffNote ? MrReviewNote.TYPE_DIFF : MrReviewNote.TYPE_OVERALL);
        incoming.setFilePath(diffNote ? (newPath != null ? newPath : oldPath) : null);
        incoming.setLineNumber(diffNote ? lineOf(position) : null);
        incoming.setAuthorUsername(author);
        // 作者查库走"本次调用内一次"的缓存：git_account_ref 在 V11 只有 ADD COLUMN、没有索引，
        // 每条 note 查一次就是一次全表扫描（手工同步 250 条 = 250 次）。用户表小，但没必要。
        incoming.setAuthorIsPlatformUser(authors.isPlatformUser(author));
        incoming.setBody(text);
        // "不适用"不是 false：GitLab 没给可解决语义（整体评论）时留 null（PRD U2）。
        incoming.setResolved(isTrue(attrs.get("resolvable")) ? Boolean.valueOf(isTrue(attrs.get("resolved"))) : null);
        incoming.setSource(MrReviewNote.SOURCE_WEBHOOK);
        incoming.setGitlabCreatedAt(createdAt);
        incoming.setGitlabUpdatedAt(updatedAt);

        UpsertOutcome outcome = upsertStandalone(incoming);
        return new IngestResult(1, outcome.inserted(), outcome.updated(), null);
    }

    // ==================== 路径二：手工同步 ====================

    /**
     * 按任务拉取一次并落库（幂等）。
     *
     * <h3>并发结构（QA 并发探针打出的 500 就是这里修掉的）</h3>
     * <ol>
     *   <li><b>按 {@code (repoId, mrIid)} 串行化</b>：{@code tryLock(5s)}。拿到就干，
     *       <b>拿不到直接 409</b>（{@link #SYNC_BUSY_MESSAGE}）——不排队、不硬扛、更不 500。</li>
     *   <li><b>拉取在事务外</b>：网络调用不该占着事务与连接。拉取失败直接抛，此时一行未写
     *       （AC11 的"无半截写入"比之前更强：连事务都还没开）。</li>
     *   <li><b>写入在 {@code TransactionTemplate} 里</b>：整批一个事务，失败全回滚。</li>
     *   <li><b>方法本身不是 {@code @Transactional}</b>：{@code @Transactional} 方法内部
     *       catch 不到"已被标 rollback-only"的事务，兜底必须站在事务边界<b>外面</b>——
     *       这是那次 500 的根因，不是风格问题。</li>
     *   <li><b>事务外层 catch {@link DataIntegrityViolationException} → 先整批重试一次 → 仍撞才 409</b>：
     *       进程内锁在多实例部署下无效，重试是跨实例<b>唯一能静默成功</b>的手段
     *       （收敛成 {@code inserted=0}，正是 AC9 要的结果），409 只留给重试后又撞的病态争用。
     *       <b>绝不能让它冒成 500</b>——那样 H2 的原文（表名、约束名、列名、内部雪花 id）
     *       会直接出现在界面上。详见 {@link #writeWithRetry}。</li>
     * </ol>
     *
     * <p><b>本版不做 60s 限流</b>：AC9 要求"紧接着再同步一次"必须成功（返回 inserted=0/updated=0），
     * 与"同任务 60s 内最多一次"直接冲突。AC12 本次标"否"，限流留 P1（设计 §八-2）。
     * 注意"同一时刻只允许一个在跑"与"60s 内只允许一次"是两件事：前者是并发控制，
     * 后者是限流；串行化后的第二次请求会正常返回 inserted=0，AC9 依然成立。</p>
     *
     * @param taskId 任务 id
     * @return 六项回执
     */
    public MrReviewNoteSyncVO syncForTask(Long taskId) {
        TaskRef ref = resolveTaskRef(taskId);
        String lockKey = lockKey(ref);
        // 引用计数：等待者归零时把锁从表里摘掉，否则同步过的每个 MR 都留一把锁，map 只增不减。
        SyncLock entry = syncLocks.compute(lockKey, (key, current) -> {
            SyncLock target = current == null ? new SyncLock() : current;
            target.waiters.incrementAndGet();
            return target;
        });
        boolean locked = false;
        try {
            locked = entry.lock.tryLock(SYNC_LOCK_WAIT_SECONDS, TimeUnit.SECONDS);
            if (!locked) {
                log.warn("同一 MR 的同步正在运行，{}s 内未拿到锁，拒绝本次请求：repo={} mr={}",
                        SYNC_LOCK_WAIT_SECONDS, ref.repoId(), ref.mrIid());
                throw BusinessException.conflict(SYNC_BUSY_MESSAGE);
            }
            // ① 拉取：事务外、网络调用。失败即抛，一行未写（AC11）。
            GitLabApiClient.DiscussionsResult result =
                    gitLabSyncService.listMergeRequestDiscussions(ref.repoId(), ref.mrIidText());
            // ② 写入：整批一个独立事务；撞唯一键先整批重试一次，仍撞才 409。
            WriteCounts counts = writeWithRetry(ref, result.notes());
            return new MrReviewNoteSyncVO(result.notes().size(), counts.inserted(), counts.updated(),
                    result.skippedSystem(), result.failed(), Instant.now().toString());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw BusinessException.conflict(SYNC_BUSY_MESSAGE);
        } finally {
            if (locked) {
                entry.lock.unlock();
            }
            syncLocks.compute(lockKey, (key, current) -> {
                if (current != entry) {
                    return current;
                }
                return entry.waiters.decrementAndGet() <= 0 && !entry.lock.isLocked() ? null : current;
            });
        }
    }

    /**
     * 整批写入，<b>撞唯一键先整批重试一次</b>，仍撞才 409。
     *
     * <h3>为什么"锁已经在了"还要重试（这一段不许当成冗余删掉）</h3>
     * <p>锁是<b>进程内</b>的（见 {@link #syncLocks}），跨实例部署时形同虚设：
     * 两个实例各自持有自己的锁表，谁也看不见谁。此时<b>唯一能让同步静默成功的手段就是重试</b>——
     * 第二次的"先查后写"会看见对方已提交的行，退化为 {@code update}，对外是
     * {@code inserted=0}（这正是 AC9 要的结果）。没有重试，跨实例双击就只剩 409，
     * 比 AC9 要求的"再点一次应该成功"更差。</p>
     *
     * <h3>三层各司其职</h3>
     * <ul>
     *   <li><b>锁</b>：单实例下省掉重复的全量拉取与重复写入（快速路径）；</li>
     *   <li><b>重试</b>：跨实例下的<b>正确性</b>——让竞态收敛成 {@code inserted=0} 而不是报错；</li>
     *   <li><b>409</b>：病态争用（重试后又撞）的兜底，文案见 {@link #SYNC_BUSY_MESSAGE}。</li>
     * </ul>
     *
     * <p><b>注意：单实例并发用例走不到这里。</b>锁会把两个线程串行化，第二个进入时对方已提交，
     * "先查后写"直接命中、根本不会撞键。要证明这条重试真的有效，必须用
     * "两个 service 实例（锁表互不可见，等价两个部署实例）"或"在 find 与 insert 之间插入竞争行"
     * 的方式构造——`MrReviewNoteSyncTest` 里各有一条。</p>
     */
    private WriteCounts writeWithRetry(TaskRef ref, List<GitLabApiClient.DiscussionNote> notes) {
        // 作者缓存跨两次尝试复用：它只依赖 users 表，与本次写入成败无关。
        AuthorIndex authors = new AuthorIndex();
        try {
            return writeInTx(ref, notes, authors);
        } catch (DataIntegrityViolationException first) {
            log.warn("MR 评审意见同步撞唯一键，整批重试一次：repo={} mr={} 原因={}",
                    ref.repoId(), ref.mrIid(), rootMessage(first));
            try {
                return writeInTx(ref, notes, authors);
            } catch (DataIntegrityViolationException again) {
                // 重试后仍撞 = 持续争用。绝不在 throw 里拼异常原文：
                // 那会把表名、约束名、列名与主键值带到界面上（QA 在 500 里见过一次）。
                log.error("MR 评审意见同步重试后仍撞唯一键，放弃本次同步：repo={} mr={}",
                        ref.repoId(), ref.mrIid(), again);
                throw BusinessException.conflict(SYNC_BUSY_MESSAGE);
            }
        }
    }

    /** 一次完整的批量写入（一个独立事务）。任何一条失败都整批回滚。 */
    private WriteCounts writeInTx(TaskRef ref, List<GitLabApiClient.DiscussionNote> notes,
                                  AuthorIndex authors) {
        WriteCounts counts = writeTx.execute(status -> {
            int inserted = 0;
            int updated = 0;
            for (GitLabApiClient.DiscussionNote note : notes) {
                UpsertOutcome outcome = upsertInBatch(fromDiscussion(ref.repoId(), ref.mrIid(), note, authors));
                inserted += outcome.inserted();
                updated += outcome.updated();
            }
            return new WriteCounts(inserted, updated);
        });
        return counts == null ? new WriteCounts(0, 0) : counts;
    }

    /** 锁表的键：<b>同一仓库的同一个 MR</b> 才互斥，不同 MR 互不影响。 */
    private static String lockKey(TaskRef ref) {
        return ref.repoId() + ":" + ref.mrIid();
    }

    /**
     * 一把同步锁 + 等待者计数。
     *
     * <p>计数只用于"没人等了就摘掉"，不能让表随 MR 数量无限增长；
     * 增删都在 {@code ConcurrentHashMap.compute} 里完成，因此计数不会读到别人的中间态。</p>
     */
    private static final class SyncLock {
        private final ReentrantLock lock = new ReentrantLock();
        private final AtomicInteger waiters = new AtomicInteger(0);
    }

    /** 一次批量写入的计数。 */
    private record WriteCounts(int inserted, int updated) {
    }

    /**
     * 读某任务的评审意见（分页 + 两组 + 全 MR 口径的计数）。
     *
     * <p><b>纯读</b>：不写 {@code code_gen_task}、不动 {@code updated_at}（AC18）。</p>
     *
     * @param taskId 任务 id
     * @param page   页码（从 1 开始；小于 1 按 1）
     * @param size   每页条数（1..200）
     */
    public MrReviewNotePageVO listForTask(Long taskId, int page, int size) {
        TaskRef ref = resolveTaskRef(taskId);
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        Page<MrReviewNote> pageData = noteRepository.findByRepoIdAndMrIidOrderByGitlabCreatedAtAscIdAsc(
                ref.repoId(), ref.mrIid(), PageRequest.of(safePage - 1, safeSize));
        long total = noteRepository.countByRepoIdAndMrIid(ref.repoId(), ref.mrIid());
        long resolvedCount = noteRepository.countByRepoIdAndMrIidAndResolvedTrue(ref.repoId(), ref.mrIid());
        // 「最近同步」取<b>全体行</b> updated_at 的最大值，不能取当前页的最大值：
        // 意见是按 GitLab 创建时间排序的，最近被写入的那条未必落在当前页——按页取会让
        // 用户翻到第二页时看到"最近同步"比第一页更早，从而以为同步在倒退。
        // 但也不能为了算这个最大值把 5000 行全水合出来（上一版就是这么写的，翻第 2/3 页照做）：
        // 一条聚合查询 + 一条"取最新那一行"的查询即可，反正只需要它俩。
        Instant lastSyncedAt = noteRepository.findLastWrittenAt(ref.repoId(), ref.mrIid());
        String lastSource = lastSyncedAt == null ? null
                : noteRepository.findFirstByRepoIdAndMrIidOrderByUpdatedAtDesc(ref.repoId(), ref.mrIid())
                        .map(MrReviewNote::getSource).orElse(null);

        List<MrReviewNoteVO> diffNotes = new ArrayList<>();
        List<MrReviewNoteVO> overallNotes = new ArrayList<>();
        for (MrReviewNote note : pageData.getContent()) {
            if (note.isDiffNote()) {
                diffNotes.add(MrReviewNoteVO.of(note));
            } else {
                overallNotes.add(MrReviewNoteVO.of(note));
            }
        }
        return new MrReviewNotePageVO(ref.mrIidText(), total, resolvedCount,
                MrReviewNoteVO.iso(lastSyncedAt), lastSource, diffNotes, overallNotes, safePage, safeSize);
    }

    // ==================== 幂等写入 ====================

    /** 一次 upsert 的结果（都写 0/1，供调用方累加）。 */
    private record UpsertOutcome(int inserted, int updated) {
    }

    /**
     * 幂等写入的总口径：<b>先查后写为主，唯一键兜底为辅（两层都要，但两条路的"救法"不同）</b>。
     *
     * <p>为什么不能只留一层：</p>
     * <ul>
     *   <li><b>只靠先查后写</b>：两个线程同时查到"没有"就会各插一次 → 唯一键异常一路冒到 500，
     *       而 GitLab 看到 500 会重试，于是形成"越失败越重投"的循环。</li>
     *   <li><b>只靠唯一键</b>：正常的重复投递（AC2 每天都在发生）也走异常路径，
     *       日志里全是 ERROR，真故障反而被淹掉。</li>
     * </ul>
     *
     * <p><b>两条路的兜底不可能写成同一份</b>（QA 并发探针发现的那条坑）：</p>
     * <ul>
     *   <li>webhook（{@link #upsertStandalone}）：无外层事务，每行自成事务，撞键可<b>当场</b>回查转 update；</li>
     *   <li>批量同步（{@link #upsertInBatch}）：整批一个事务，撞键会把它标成 rollback-only，
     *       当场救是死代码，只能整批重来一次（{@link #writeWithRetry}）。</li>
     * </ul>
     *
     * <p><b>什么时候真的写库</b>：只有"有变化"才写——{@code resolved} 变了、
     * {@code gitlab_updated_at} 变了、或来源变了（webhook ↔ 手工同步）。
     * 这直接决定 AC2/AC9 的计数：同一条意见重投/重拉时 {@code inserted=0, updated=0}，
     * 且 {@code created_at} 一个字都不动。</p>
     *
     * <p>单行写入（<b>批量事务内</b>用）：撞唯一键直接抛，由 {@link #writeWithRetry} 整批重来。
     *
     * <p>为什么不在这里 catch：事务内的唯一键冲突会把这个事务标成 rollback-only，
     * 在这里"回查 + 转 update"是死代码（第二次写必然以 rollback 收场）。要救只能整批重来，
     * 因为冲突的另一方是<b>别的</b>已完成事务，而不是本批里的另一条。</p>
     */
    private UpsertOutcome upsertInBatch(MrReviewNote incoming) {
        MrReviewNote existing = noteRepository
                .findFirstByRepoIdAndGitlabNoteId(incoming.getRepoId(), incoming.getGitlabNoteId())
                .orElse(null);
        if (existing == null) {
            insertRow(incoming);
            return new UpsertOutcome(1, 0);
        }
        return applyUpdate(existing, incoming) ? new UpsertOutcome(0, 1) : new UpsertOutcome(0, 0);
    }

    /**
     * 单行写入（<b>webhook 路径</b>用）：本方法不在事务里，每行自成事务，撞键可当场救回。
     *
     * <p>webhook 是并发来源（同一 MR 多条意见同秒投递、GitLab 会重投）。两个线程同时查到
     * "没有"就会各插一次；here 的 catch 能把它退化成一次 update，因为
     * {@code saveAndFlush} 已经提交完、异常抛出时事务边界就在这一行上，不需要重来整批。</p>
     */
    private UpsertOutcome upsertStandalone(MrReviewNote incoming) {
        MrReviewNote existing = noteRepository
                .findFirstByRepoIdAndGitlabNoteId(incoming.getRepoId(), incoming.getGitlabNoteId())
                .orElse(null);
        if (existing == null) {
            try {
                insertRow(incoming);
                return new UpsertOutcome(1, 0);
            } catch (DataIntegrityViolationException e) {
                MrReviewNote raced = noteRepository
                        .findFirstByRepoIdAndGitlabNoteId(incoming.getRepoId(), incoming.getGitlabNoteId())
                        .orElse(null);
                if (raced == null) {
                    // 撞的不是那条唯一键（例如列约束），不能当成并发重复而悄悄吞掉。
                    throw e;
                }
                log.warn("MR 评审意见并发插入撞唯一键，退化为更新：repo={} note={}",
                        incoming.getRepoId(), incoming.getGitlabNoteId());
                return applyUpdate(raced, incoming) ? new UpsertOutcome(0, 1) : new UpsertOutcome(0, 0);
            }
        }
        return applyUpdate(existing, incoming) ? new UpsertOutcome(0, 1) : new UpsertOutcome(0, 0);
    }

    /** 真插入一行（补齐 id 与三个时间；{@code saveAndFlush} 让唯一键冲突在这一行上浮现）。 */
    private void insertRow(MrReviewNote incoming) {
        Instant now = Instant.now();
        incoming.setId(idGenerator.nextId());
        incoming.setFetchedAt(now);
        incoming.setCreatedAt(now);
        incoming.setUpdatedAt(now);
        if (incoming.getAuthorIsPlatformUser() == null) {
            incoming.setAuthorIsPlatformUser(Boolean.FALSE);
        }
        noteRepository.saveAndFlush(incoming);
    }

    /**
     * 已存在 → 按判据决定要不要刷新。
     *
     * <p><b>三个时间的语义在这里落地（逐字实现，见 V49 注释五）</b>：
     * {@code fetchedAt} 不碰（首次入库时间，永不更新）；{@code createdAt} 不碰（永不变）；
     * {@code updatedAt} 只在真写库时更新。</p>
     *
     * @return 是否真的写了一次库
     */
    private boolean applyUpdate(MrReviewNote existing, MrReviewNote incoming) {
        boolean gitlabUpdated =
                !Objects.equals(existing.getGitlabUpdatedAt(), incoming.getGitlabUpdatedAt());
        boolean resolvedChanged = !Objects.equals(existing.getResolved(), incoming.getResolved());
        boolean changed = false;
        if (gitlabUpdated || resolvedChanged) {
            existing.setBody(incoming.getBody());
            existing.setFilePath(incoming.getFilePath());
            existing.setLineNumber(incoming.getLineNumber());
            existing.setNoteType(incoming.getNoteType());
            existing.setDiscussionId(incoming.getDiscussionId());
            existing.setResolved(incoming.getResolved());
            existing.setGitlabUpdatedAt(incoming.getGitlabUpdatedAt());
            changed = true;
        }
        // 来源<b>每次写入</b>都更新为本次来源：页面要能回答"这条是自动收到的还是人点同步补齐的"（US4）。
        if (!Objects.equals(existing.getSource(), incoming.getSource())) {
            existing.setSource(incoming.getSource());
            changed = true;
        }
        if (!changed) {
            return false;
        }
        existing.setUpdatedAt(Instant.now());
        noteRepository.save(existing);
        return true;
    }

    /** 客户端解析结果 → 待落库实体（来源记为手工同步）。 */
    private MrReviewNote fromDiscussion(Long repoId, Integer mrIid, GitLabApiClient.DiscussionNote note,
                                        AuthorIndex authors) {
        MrReviewNote entity = new MrReviewNote();
        entity.setRepoId(repoId);
        entity.setMrIid(mrIid);
        entity.setGitlabNoteId(note.gitlabNoteId());
        entity.setDiscussionId(note.discussionId());
        entity.setNoteType(note.noteType() == null ? MrReviewNote.TYPE_OVERALL : note.noteType());
        entity.setFilePath(note.filePath());
        entity.setLineNumber(note.lineNumber());
        entity.setAuthorUsername(note.authorUsername());
        entity.setAuthorIsPlatformUser(authors.isPlatformUser(note.authorUsername()));
        entity.setBody(note.body() == null ? "" : note.body());
        entity.setResolved(note.resolved());
        entity.setSource(MrReviewNote.SOURCE_MANUAL_SYNC);
        entity.setGitlabCreatedAt(note.gitlabCreatedAt());
        entity.setGitlabUpdatedAt(note.gitlabUpdatedAt() == null ? note.gitlabCreatedAt() : note.gitlabUpdatedAt());
        return entity;
    }

    // ==================== 作者 → 是否平台用户 ====================

    /**
     * 「该 GitLab 账号是不是平台用户」的<b>单次调用内缓存</b>。
     *
     * <p>判据只有一处：{@code users.git_account_ref}（可空、<b>非唯一</b>，见 V11:357），
     * 结果<b>仅用于展示标记</b>，任何地方不得据此授权（PRD U5）。</p>
     *
     * <p>为什么要缓存：这一列在 V11 里只 ADD COLUMN、没有索引，每条 note 查一次就是一次全表扫描
     * （手工同步 250 条 = 250 次）。用户表小，但一次同步里同一个作者往往出现几十次，
     * 按作者去重后通常只剩 3~5 次查询。第二段若要按作者做统计，得先给这一列补索引。</p>
     */
    private final class AuthorIndex {

        private final Map<String, Boolean> cache = new LinkedHashMap<>();

        /** 该账号名是否已登记；{@code null}/{@code 空白} 一律 false（未登记不是错误）。 */
        private boolean isPlatformUser(String authorUsername) {
            String key = authorUsername == null ? "" : authorUsername.trim();
            if (key.isEmpty()) {
                return false;
            }
            Boolean cached = cache.get(key);
            if (cached != null) {
                return cached;
            }
            boolean exists = userRepository.existsByGitAccountRef(key);
            cache.put(key, exists);
            return exists;
        }
    }

    // ==================== 任务 → (repoId, mrIid) ====================

    /** 关联键：任务的仓库 + MR iid（<b>不是</b> task_id，见 V49 注释与 AC5）。 */
    private record TaskRef(Long repoId, Integer mrIid, String mrIidText) {
    }

    /**
     * 由任务取关联键。任务不存在 → 404；没有可用 mrIid → <b>409</b>（与 {@code retry-files} 同口径）。
     *
     * <p>{@code code_gen_task.mr_iid} 是 {@code VARCHAR(64)}（历史原因），本表是 {@code INT}：
     * 转换失败（脏数据）与"没有 mrIid"走<b>同一个出口</b>，不新增第二种文案（设计 §八-6）。</p>
     */
    private TaskRef resolveTaskRef(Long taskId) {
        CodeGenTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> BusinessException.notFound("代码生成任务不存在：" + taskId));
        String raw = task.getMrIid();
        Integer mrIid = intOf(raw);
        if (mrIid == null || task.getRepoId() == null) {
            throw BusinessException.conflict(NO_MR_MESSAGE);
        }
        return new TaskRef(task.getRepoId(), mrIid, raw.trim());
    }

    // ==================== 解析辅助 ====================

    /**
     * 记一笔"这条事件与我无关"并返回 ignored 结果。
     *
     * <p><b>note id 必须进日志</b>（有则记）：出问题时人手里只有 GitLab 页面上那串 note id，
     * 拿它才能在日志里定位"到底是哪一条被丢了、为什么"。只记 mrIid 的话，
     * 一个 MR 上几十条意见里丢了一条，等于查不出来。</p>
     *
     * <p>一律 WARN 而不是 ERROR：这是"这条事件与我无关"的正常形态，不是故障。
     * <b>绝不记 body</b>——评审正文是客户内容，日志的访问面比库大得多。</p>
     */
    private IngestResult ignore(String reason, String detail, Integer mrIid, Long gitlabNoteId) {
        log.warn("GitLab note 事件未处理：reason={} detail={} mrIid={} noteId={}",
                reason, detail, mrIid, gitlabNoteId);
        return new IngestResult(0, 0, 0, reason);
    }

    /**
     * note 事件里<b>合并请求</b>的 iid：{@code merge_request.iid} → {@code object_attributes.noteable_iid}。
     *
     * <p><b>绝不读 {@code object_attributes.iid}</b>：在 note 事件里那是这条 note 自己的 iid。</p>
     */
    private Integer noteMrIid(Map<String, Object> body, Map<String, Object> attrs) {
        Integer fromMr = intOf(mapOf(body.get("merge_request")).get("iid"));
        if (fromMr != null) {
            return fromMr;
        }
        return intOf(attrs.get("noteable_iid"));
    }

    /** webhook 的 project id：优先 {@code project.id}，兼容顶层 {@code project_id}。 */
    private Long projectIdOf(Map<String, Object> body) {
        Long fromProject = longOf(mapOf(body.get("project")).get("id"));
        return fromProject != null ? fromProject : longOf(body.get("project_id"));
    }

    /** 作者账号名：note 事件顶层是 {@code user.username}，个别形状给 {@code object_attributes.author.username}。 */
    private String noteAuthor(Map<String, Object> body, Map<String, Object> attrs) {
        String top = str(mapOf(body.get("user")).get("username"));
        if (top != null) {
            return top;
        }
        return str(mapOf(attrs.get("author")).get("username"));
    }

    /** 行号：{@code new_line} → 空则 {@code old_line} → 都空则 null（删除行的意见只有 old_line）。 */
    private Integer lineOf(Map<String, Object> position) {
        Integer newLine = intOf(position.get("new_line"));
        return newLine != null ? newLine : intOf(position.get("old_line"));
    }

    /** 任意值 → 字符串 Map（非 Map 返回空 Map），键统一成 String。 */
    private static Map<String, Object> mapOf(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k), v));
            return out;
        }
        return Map.of();
    }

    /** 任意值 → 非空字符串；空串与 null 一律返回 null（"空"与"没有"在这个上下文里结论相同）。 */
    private static String str(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? null : text;
    }

    private static Long longOf(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        String text = str(value);
        if (text == null) {
            return null;
        }
        try {
            return Long.parseLong(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer intOf(Object value) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        String text = str(value);
        if (text == null) {
            return null;
        }
        try {
            return Integer.valueOf(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isTrue(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        String text = str(value);
        return text != null && Boolean.parseBoolean(text);
    }

    /**
     * 取最内层异常消息（H2 的唯一键原文在 cause 链最深处）。
     *
     * <p><b>只进日志，不进响应体</b>：那段原文里带表名、索引名和主键值，
     * 抛给用户既泄露内部结构，也帮不了他做任何事。</p>
     */
    private static String rootMessage(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage();
        return message == null ? root.getClass().getSimpleName() : message;
    }
}
