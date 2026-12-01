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
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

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
 * 一次"这条 Issue 评论与我无关"就把整个集成搞停，代价远大于收益（PRD P0-2）。
 * 所以本类<b>永不抛 {@link BusinessException}</b>；只有真正的存储故障会向上抛（那不是 4xx，
 * 且必须让 GitLab 重投，静默吞掉等于永久丢意见）。</p>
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

    private final MrReviewNoteRepository noteRepository;
    private final RepoRepository repoRepository;
    private final CodeGenTaskRepository taskRepository;
    private final UserRepository userRepository;
    private final GitLabSyncService gitLabSyncService;
    private final IdGenerator idGenerator;

    public MrReviewNoteService(MrReviewNoteRepository noteRepository,
                               RepoRepository repoRepository,
                               CodeGenTaskRepository taskRepository,
                               UserRepository userRepository,
                               GitLabSyncService gitLabSyncService,
                               IdGenerator idGenerator) {
        this.noteRepository = noteRepository;
        this.repoRepository = repoRepository;
        this.taskRepository = taskRepository;
        this.userRepository = userRepository;
        this.gitLabSyncService = gitLabSyncService;
        this.idGenerator = idGenerator;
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
        Map<String, Object> attrs = mapOf(body.get("object_attributes"));
        if (attrs.isEmpty()) {
            return ignore(IGNORED_MALFORMED, "缺 object_attributes", null);
        }
        String noteableType = str(attrs.get("noteable_type"));
        if (!"MergeRequest".equals(noteableType)) {
            return ignore(IGNORED_NOT_MERGE_REQUEST_NOTE,
                    "noteable_type=" + (noteableType == null ? "<空>" : noteableType), null);
        }
        if (isTrue(attrs.get("system"))) {
            return ignore(IGNORED_SYSTEM_NOTE, "系统消息不是人写的意见", null);
        }
        Long gitlabNoteId = longOf(attrs.get("id"));
        Integer mrIid = noteMrIid(body, attrs);
        if (gitlabNoteId == null || mrIid == null) {
            return ignore(IGNORED_MALFORMED,
                    "缺 note id 或 MR iid（note id=" + gitlabNoteId + "，mrIid=" + mrIid + "）", null);
        }
        Long projectId = projectIdOf(body);
        if (projectId == null) {
            return ignore(IGNORED_MALFORMED, "缺 project.id", mrIid);
        }
        Repo repo = repoRepository.findFirstByProjectId(String.valueOf(projectId)).orElse(null);
        if (repo == null) {
            // 没有页面能展示它：落库只会留下一行谁也看不见的数据（AC6）。
            return ignore(IGNORED_UNKNOWN_PROJECT, "project.id=" + projectId + " 未映射到平台仓库", mrIid);
        }
        String author = noteAuthor(body, attrs);
        if (author == null) {
            return ignore(IGNORED_MALFORMED, "缺 user.username", mrIid);
        }
        String text = str(attrs.get("note"));
        if (text == null) {
            return ignore(IGNORED_MALFORMED, "缺 object_attributes.note（正文）", mrIid);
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
            return ignore(IGNORED_MALFORMED, "created_at/updated_at 缺失或不可解析", mrIid);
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
        incoming.setAuthorIsPlatformUser(userRepository.existsByGitAccountRef(author));
        incoming.setBody(text);
        // "不适用"不是 false：GitLab 没给可解决语义（整体评论）时留 null（PRD U2）。
        incoming.setResolved(isTrue(attrs.get("resolvable")) ? Boolean.valueOf(isTrue(attrs.get("resolved"))) : null);
        incoming.setSource(MrReviewNote.SOURCE_WEBHOOK);
        incoming.setGitlabCreatedAt(createdAt);
        incoming.setGitlabUpdatedAt(updatedAt);

        UpsertOutcome outcome = upsert(incoming);
        return new IngestResult(1, outcome.inserted(), outcome.updated(), null);
    }

    // ==================== 路径二：手工同步 ====================

    /**
     * 按任务拉取一次并落库（幂等）。
     *
     * <p><b>先拉完再写</b>：{@code listMergeRequestDiscussions} 失败会直接抛，一条都不写；
     * 加上方法级 {@code @Transactional}，AC11 的"无半截写入"有双重保证。</p>
     *
     * <p><b>本版不做 60s 限流</b>：AC9 要求"紧接着再同步一次"必须成功（返回 inserted=0/updated=0），
     * 与"同任务 60s 内最多一次"直接冲突。AC12 本次标"否"，限流留 P1（设计 §八-2）。</p>
     *
     * @param taskId 任务 id
     * @return 六项回执
     */
    @Transactional
    public MrReviewNoteSyncVO syncForTask(Long taskId) {
        TaskRef ref = resolveTaskRef(taskId);
        GitLabApiClient.DiscussionsResult result =
                gitLabSyncService.listMergeRequestDiscussions(ref.repoId(), ref.mrIidText());
        List<MrReviewNote> incoming = new ArrayList<>();
        for (GitLabApiClient.DiscussionNote note : result.notes()) {
            incoming.add(fromDiscussion(ref.repoId(), ref.mrIid(), note));
        }
        int inserted = 0;
        int updated = 0;
        for (MrReviewNote note : incoming) {
            UpsertOutcome outcome = upsert(note);
            inserted += outcome.inserted();
            updated += outcome.updated();
        }
        return new MrReviewNoteSyncVO(result.notes().size(), inserted, updated,
                result.skippedSystem(), result.failed(), Instant.now().toString());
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
        // 「最近同步」必须取<b>全体行</b> updated_at 的最大值，不能取当前页的最大值：
        // 意见是按 GitLab 创建时间排序的，最近被写入的那条未必落在当前页——按页取会让
        // 用户翻到第二页时看到"最近同步"比第一页更早，从而以为同步在倒退。
        List<MrReviewNote> all = noteRepository.findByRepoIdAndMrIidOrderByGitlabCreatedAtAscIdAsc(
                ref.repoId(), ref.mrIid(), Pageable.unpaged()).getContent();
        MrReviewNote latest = all.stream()
                .max(Comparator.comparing(MrReviewNote::getUpdatedAt,
                        Comparator.nullsFirst(Comparator.naturalOrder())))
                .orElse(null);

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
                latest == null ? null : MrReviewNoteVO.iso(latest.getUpdatedAt()),
                latest == null ? null : latest.getSource(),
                diffNotes, overallNotes, safePage, safeSize);
    }

    // ==================== 幂等写入 ====================

    /** 一次 upsert 的结果（都写 0/1，供调用方累加）。 */
    private record UpsertOutcome(int inserted, int updated) {
    }

    /**
     * 幂等写入：<b>先查后写为主，唯一键兜底为辅（两层都要）</b>。
     *
     * <p>为什么不能只留一层：</p>
     * <ul>
     *   <li><b>只靠先查后写</b>：webhook 是并发来源（同一 MR 多条意见同秒投递、GitLab 会重投），
     *       两个线程同时查到"没有"就会各插一次 → 唯一键异常一路冒到 500，
     *       而 GitLab 看到 500 会重试，于是形成"越失败越重投"的循环。</li>
     *   <li><b>只靠唯一键</b>：正常的重复投递（AC2 每天都在发生）也走异常路径，
     *       日志里全是 ERROR，真故障反而被淹掉。</li>
     * </ul>
     * <p>两层叠加后：常规路径干净，竞态退化为一次 update 而不是失败。</p>
     *
     * <p><b>什么时候真的写库</b>：只有"有变化"才写——{@code resolved} 变了、
     * {@code gitlab_updated_at} 变了、或来源变了（webhook ↔ 手工同步）。
     * 这直接决定 AC2/AC9 的计数：同一条意见重投/重拉时 {@code inserted=0, updated=0}，
     * 且 {@code created_at} 一个字都不动。</p>
     */
    private UpsertOutcome upsert(MrReviewNote incoming) {
        MrReviewNote existing = noteRepository
                .findFirstByRepoIdAndGitlabNoteId(incoming.getRepoId(), incoming.getGitlabNoteId())
                .orElse(null);
        if (existing == null) {
            Instant now = Instant.now();
            incoming.setId(idGenerator.nextId());
            incoming.setFetchedAt(now);
            incoming.setCreatedAt(now);
            incoming.setUpdatedAt(now);
            if (incoming.getAuthorIsPlatformUser() == null) {
                incoming.setAuthorIsPlatformUser(Boolean.FALSE);
            }
            try {
                // saveAndFlush：让唯一键冲突<b>在这里</b>浮现，而不是等到事务提交时才炸
                // （那时已经出了 try，兜底分支永远进不去）。
                noteRepository.saveAndFlush(incoming);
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
    private MrReviewNote fromDiscussion(Long repoId, Integer mrIid, GitLabApiClient.DiscussionNote note) {
        MrReviewNote entity = new MrReviewNote();
        entity.setRepoId(repoId);
        entity.setMrIid(mrIid);
        entity.setGitlabNoteId(note.gitlabNoteId());
        entity.setDiscussionId(note.discussionId());
        entity.setNoteType(note.noteType() == null ? MrReviewNote.TYPE_OVERALL : note.noteType());
        entity.setFilePath(note.filePath());
        entity.setLineNumber(note.lineNumber());
        entity.setAuthorUsername(note.authorUsername());
        entity.setAuthorIsPlatformUser(userRepository.existsByGitAccountRef(note.authorUsername()));
        entity.setBody(note.body() == null ? "" : note.body());
        entity.setResolved(note.resolved());
        entity.setSource(MrReviewNote.SOURCE_MANUAL_SYNC);
        entity.setGitlabCreatedAt(note.gitlabCreatedAt());
        entity.setGitlabUpdatedAt(note.gitlabUpdatedAt() == null ? note.gitlabCreatedAt() : note.gitlabUpdatedAt());
        return entity;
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

    private IngestResult ignore(String reason, String detail, Integer mrIid) {
        // 一律 WARN 而不是 ERROR：这是"这条事件与我无关"的正常形态，不是故障。
        // 日志里带 mrIid（有的话）便于事后回答"那条意见为什么没进来"。
        log.warn("GitLab note 事件未处理：reason={} detail={} mrIid={}", reason, detail, mrIid);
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
}
