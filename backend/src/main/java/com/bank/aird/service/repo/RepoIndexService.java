package com.bank.aird.service.repo;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.config.GitHubConfig;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.config.RepoRetrievalConfig;
import com.bank.aird.config.StorageService;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoMemoryChangeLog;
import com.bank.aird.entity.RepoMemoryChunk;
import com.bank.aird.entity.RepoMemoryIndex;
import com.bank.aird.enums.ChangeSource;
import com.bank.aird.enums.EmbeddingMode;
import com.bank.aird.enums.IndexLevel;
import com.bank.aird.enums.IndexStatus;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.RepoMemoryChangeLogRepository;
import com.bank.aird.repository.RepoMemoryChunkRepository;
import com.bank.aird.repository.RepoMemoryIndexRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.identity.RepoReadTokenResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 仓库记忆三层服务（对齐 07 §5 / §9.3）。
 *
 * <p>第1层全量索引 {@link #fullIndex(Long)}：获取源码树 → 解析模块/包/类 → 生成「仓库地图」
 * （模块清单 + 职责 + 关键类摘要）→ 写 {@code RepoMemoryIndex}({@code INDEXED}) +
 * {@code RepoMemoryChunk}；大文件/向量存 OBS {@code repo-memory/{repoKey}/{commit}/}。</p>
 *
 * <p>第3层增量更新 {@link #incrementalIndex} ：只处理变化文件（added/modified/deleted）局部重嵌，
 * 写 {@code RepoMemoryChangeLog}，{@code RepoMemoryIndex.status=INCREMENTAL}。</p>
 *
 * <p><b>源码获取</b>：无 JGit → 真实模式用 GitLab/GitHub Archive API（zip）+ 本地解包；演示模式
 * （{@code app.repo.index.mock=true} <b>且</b>对应托管平台的 API 客户端本身也是 mock）返回内置样例源码树。</p>
 *
 * <p><b>两条不许再退回去的红线</b>（都是「界面说成功、实际是假的」）：</p>
 * <ol>
 *   <li><b>真实模式不许返回样例树</b>：只要接了真实 GitLab/GitHub，就必须走 HTTP。
 *       {@code index.mock} 的用途是「没有 GitLab 时也能演示」，它不能覆盖「已经接了真实 GitLab」
 *       这个更强的意图——曾经写成 {@code indexMock || gitLabConfig.isMock()}，于是默认配置下
 *       任何仓库（包括指向不存在项目的）都能「索引成功 6 个文件」，那是内置样例工程。</li>
 *   <li><b>不许把 {@code HEAD} 当提交号</b>：{@link #resolveCommit} 解析不到就抛错，
 *       不再回退占位符。写一条 {@code commitSha="HEAD"} 的索引行等于给后续所有「以索引为依据」
 *       的证据绑定提供一个不存在的锚点。</li>
 * </ol>
 *
 * <p><b>历史脏数据</b>（本轮修复前可能已写入，<b>不自动清理</b>，先人工确认再处理）：</p>
 * <pre>{@code
 * -- 索引行：commit_sha 或对象键里带 HEAD
 * SELECT id, repo_id, branch, commit_sha, status, index_object_key, updated_at
 *   FROM repo_memory_index
 *  WHERE UPPER(commit_sha) = 'HEAD' OR UPPER(index_object_key) LIKE '%/HEAD/%';
 * -- 增量变更记录：from/to 里带 HEAD
 * SELECT id, repo_id, from_commit, to_commit, status, created_at
 *   FROM repo_memory_change_log
 *  WHERE UPPER(from_commit) = 'HEAD' OR UPPER(to_commit) = 'HEAD';
 * }</pre>
 * <p>这些行的共同特征：{@code status} 是 {@code INDEXED}/{@code INCREMENTAL} 但锚点不存在。
 * 处置方式：对相应仓库重跑一次全量索引（会覆盖索引行并重建片段），再按需删除脏变更记录。</p>
 */
@Service
public class RepoIndexService {

    private static final Logger log = LoggerFactory.getLogger(RepoIndexService.class);
    private static final Pattern SYMBOL =
            Pattern.compile("\\b(?:class|interface|enum|record)\\s+([A-Za-z_$][\\w$]*)");

    /** 变更类型常量。 */
    public static final String ADDED = "ADDED";
    public static final String MODIFIED = "MODIFIED";
    public static final String DELETED = "DELETED";

    private final RepoService repoService;
    private final RepoMemoryIndexRepository indexRepository;
    private final RepoMemoryChunkRepository chunkRepository;
    private final RepoMemoryChangeLogRepository changeLogRepository;
    private final StorageService storageService;
    private final GitLabApiClient gitLabApiClient;
    private final GitHubApiClient gitHubApiClient;
    private final GitLabConfig gitLabConfig;
    private final GitHubConfig gitHubConfig;
    private final RepoRetrievalConfig retrievalConfig;
    private final RepoContextRetriever contextRetriever;
    private final AuditLogService auditLogService;
    private final IdGenerator idGenerator;
    private final RepoReadTokenResolver tokenResolver;

    @Value("${app.repo.index.mock:true}")
    private boolean indexMock;
    @Value("${app.repo.index.tmp-dir:./data/repo-index}")
    private String indexTmpDir;
    @Value("${app.repo.index.batch-size:500}")
    private int batchSize;

    public RepoIndexService(RepoService repoService,
                            RepoMemoryIndexRepository indexRepository,
                            RepoMemoryChunkRepository chunkRepository,
                            RepoMemoryChangeLogRepository changeLogRepository,
                            StorageService storageService,
                            GitLabApiClient gitLabApiClient,
                            GitHubApiClient gitHubApiClient,
                            GitLabConfig gitLabConfig,
                            GitHubConfig gitHubConfig,
                            RepoRetrievalConfig retrievalConfig,
                            RepoContextRetriever contextRetriever,
                            AuditLogService auditLogService,
                            IdGenerator idGenerator,
                            RepoReadTokenResolver tokenResolver) {
        this.repoService = repoService;
        this.indexRepository = indexRepository;
        this.chunkRepository = chunkRepository;
        this.changeLogRepository = changeLogRepository;
        this.storageService = storageService;
        this.gitLabApiClient = gitLabApiClient;
        this.gitHubApiClient = gitHubApiClient;
        this.gitLabConfig = gitLabConfig;
        this.gitHubConfig = gitHubConfig;
        this.retrievalConfig = retrievalConfig;
        this.contextRetriever = contextRetriever;
        this.auditLogService = auditLogService;
        this.idGenerator = idGenerator;
        this.tokenResolver = tokenResolver;
    }

    // ---------- 第1层：全量索引 ----------

    /**
     * 全量索引（无操作人上下文：后台任务 / 兼容旧调用）。
     *
     * <p>只是 {@link #fullIndex(Long, Long)} 的 {@code userId=null} 版本：拿不到个人凭据，
     * 但仓库绑定凭据与全局 Token 仍然有效。</p>
     */
    @Transactional
    public RepoMemoryIndex fullIndex(Long repoId) {
        return fullIndex(repoId, null);
    }

    /**
     * 全量索引（首次接入一次性/低频）。
     *
     * <p><b>顺序刻意如此</b>：先解析读凭据 → 再解析 commit → 最后才取源码树。
     * 三步都必须在<b>写库之前</b>失败，这样「没凭据」「分支不存在」不会留下一条
     * {@code INDEXED} 的假记录。真实模式下无凭据 → 直接抛错（不匿名请求）。</p>
     *
     * @param repoId 仓库
     * @param userId 当前操作人（用于取个人 Git 凭据；可空）
     * @return 落库后的索引行
     */
    @Transactional
    public RepoMemoryIndex fullIndex(Long repoId, Long userId) {
        Repo repo = repoService.getOrThrow(repoId);
        String branch = requireBranch(repo);
        String token = readToken(repo, userId, "代码索引");
        String commit = resolveCommit(repo, branch, token);
        List<SourceFile> tree = sourceTree(repo, branch, token);
        EmbeddingMode mode = contextRetriever.effectiveMode();

        List<RepoMemoryChunk> chunks = new ArrayList<>();
        Set<String> modules = new LinkedHashSet<>();
        Map<String, Integer> langDist = new LinkedHashMap<>();
        int vectorCount = 0;
        for (SourceFile file : tree) {
            RepoMemoryChunk chunk = parseChunk(repo, commit, mode, file, null);
            if (chunk.getModulePath() != null) {
                modules.add(chunk.getModulePath());
            }
            langDist.merge(language(file.path()), 1, Integer::sum);
            if (chunk.getVectorRef() != null) {
                vectorCount++;
            }
            chunks.add(chunk);
        }

        // 全量重建：先清空旧片段
        chunkRepository.deleteByRepoId(repoId);

        RepoMemoryIndex index = currentOrNew(repoId);
        if (index.getId() == null) {
            index.setId(idGenerator.nextId());
        }
        index.setRepoId(repoId);
        index.setBranch(branch);
        index.setCommitSha(commit);
        index.setLevel(IndexLevel.MODULE);
        index.setStatus(IndexStatus.INDEXED);
        index.setFileCount(tree.size());
        index.setModuleCount(modules.size());
        index.setVectorCount(vectorCount);
        index.setEmbeddingMode(mode);
        index.setEmbeddingModel(mode == EmbeddingMode.VECTOR ? retrievalConfig.getEmbeddingModel() : null);
        index.setLastFullIndexAt(Instant.now());
        index.setUpdatedAt(Instant.now());
        String objectKey = "repo-memory/" + repo.getRepoKey() + "/" + commit + "/index.bin";
        index.setIndexObjectKey(storageService.store(buildIndexBlob(repo, commit, tree, chunks), objectKey));
        index.setMetaJson(JsonUtil.toJson(metaOf(repo, commit, tree.size(), modules, langDist)));
        RepoMemoryIndex saved = indexRepository.save(index);

        for (RepoMemoryChunk c : chunks) {
            c.setIndexId(saved.getId());
        }
        saveInBatches(chunks);

        auditLogService.log(null, null, "system", "REPO_INDEX_FULL",
                null, index.getStatus().name(),
                Map.of("repoId", repoId, "commit", commit, "files", tree.size(), "modules", modules.size()));
        log.info("仓库 {} 全量索引完成：文件 {}、模块 {}、片段 {}、模式 {}",
                repoId, tree.size(), modules.size(), chunks.size(), mode);
        return saved;
    }

    // ---------- 第3层：增量更新 ----------

    /**
     * 增量更新（只处理变化文件）。
     *
     * @param changedFiles 变化文件清单（可空；为空时按当前源码树与已索引片段 diff 推导）
     */
    @Transactional
    public RepoMemoryChangeLog incrementalIndex(Long repoId, String fromCommit, String toCommit,
                                                List<ChangedFile> changedFiles, ChangeSource source) {
        return incrementalIndex(repoId, fromCommit, toCommit, changedFiles, source, null);
    }

    /**
     * 增量更新（带操作人：可用个人 Git 凭据读仓库）。
     *
     * <p>{@code toCommit} 若为空或是字面量 {@code HEAD}，一律改为向平台解析真实 sha——
     * 调用方传 {@code HEAD} 与「解析失败退回 HEAD」是同一个毛病：把不存在的锚点写进库里。</p>
     *
     * @param repoId       仓库
     * @param fromCommit   起点 commit（可空）
     * @param toCommit     目标 commit（可空 / {@code HEAD} → 解析真实 sha）
     * @param changedFiles 变化文件清单（可空）
     * @param source       变更来源
     * @param userId       当前操作人（可空）
     */
    @Transactional
    public RepoMemoryChangeLog incrementalIndex(Long repoId, String fromCommit, String toCommit,
                                                List<ChangedFile> changedFiles, ChangeSource source,
                                                Long userId) {
        Repo repo = repoService.getOrThrow(repoId);
        String branch = requireBranch(repo);
        String token = readToken(repo, userId, "增量索引");
        RepoMemoryIndex index = currentOrNew(repoId);
        if (index.getId() == null) {
            // 尚无全量基线 → 先建基线（fullIndex 内部会再解析一次凭据，解密开销可忽略，
            // 也不缓存明文 token —— 明文在内存里待得越久越不该）
            index = fullIndex(repoId, userId);
        }
        String commit = normalizeCommitParam(toCommit);
        if (commit == null) {
            commit = resolveCommit(repo, branch, token);
        }
        List<SourceFile> tree = sourceTree(repo, branch, token);
        Map<String, String> contentByPath = new HashMap<>();
        for (SourceFile f : tree) {
            contentByPath.put(f.path(), f.content());
        }
        EmbeddingMode mode = contextRetriever.effectiveMode();

        List<ChangedFile> changes = (changedFiles == null || changedFiles.isEmpty())
                ? deriveChanges(repoId, contentByPath) : normalize(changedFiles);

        Map<String, RepoMemoryChunk> existingByPath = new HashMap<>();
        for (RepoMemoryChunk c : chunkRepository.findByRepoId(repoId)) {
            if (c.getFilePath() != null) {
                existingByPath.put(c.getFilePath(), c);
            }
        }

        int added = 0, modified = 0, deleted = 0;
        for (ChangedFile cf : changes) {
            String type = cf.changeType();
            if (DELETED.equals(type)) {
                RepoMemoryChunk existing = existingByPath.remove(cf.filePath());
                if (existing != null) {
                    chunkRepository.delete(existing);
                    deleted++;
                }
                continue;
            }
            String content = contentByPath.get(cf.filePath());
            if (content == null) {
                // 变化文件不在当前树（内容不可得）→ 跳过
                continue;
            }
            String newHash = sha256(content);
            RepoMemoryChunk existing = existingByPath.get(cf.filePath());
            if (existing != null && newHash.equals(existing.getContentHash())) {
                // 内容未变 → 去重，不重复嵌入
                continue;
            }
            RepoMemoryChunk fresh = parseChunk(repo, commit, mode, new SourceFile(cf.filePath(), content),
                    existing);
            fresh.setRepoId(repoId);
            fresh.setIndexId(index.getId());
            chunkRepository.save(fresh);
            existingByPath.put(cf.filePath(), fresh);
            if (existing == null) {
                added++;
            } else {
                modified++;
            }
        }

        RepoMemoryChangeLog changeLog = new RepoMemoryChangeLog();
        changeLog.setId(idGenerator.nextId());
        changeLog.setRepoId(repoId);
        changeLog.setFromCommit(fromCommit);
        changeLog.setToCommit(commit);
        changeLog.setSource(source == null ? ChangeSource.MANUAL : source);
        changeLog.setChangedFilesJson(JsonUtil.toJson(changes));
        changeLog.setAddedCount(added);
        changeLog.setModifiedCount(modified);
        changeLog.setDeletedCount(deleted);
        changeLog.setStatus(IndexStatus.INCREMENTAL);
        changeLog.setCreatedAt(Instant.now());
        RepoMemoryChangeLog savedLog = changeLogRepository.save(changeLog);

        // 更新索引统计与状态
        List<RepoMemoryChunk> all = chunkRepository.findByRepoId(repoId);
        Set<String> modules = new LinkedHashSet<>();
        int vectorCount = 0;
        for (RepoMemoryChunk c : all) {
            if (c.getModulePath() != null) {
                modules.add(c.getModulePath());
            }
            if (c.getVectorRef() != null) {
                vectorCount++;
            }
        }
        index.setCommitSha(commit);
        index.setStatus(IndexStatus.INCREMENTAL);
        index.setFileCount(all.size());
        index.setModuleCount(modules.size());
        index.setVectorCount(vectorCount);
        index.setLastIncrementalAt(Instant.now());
        index.setUpdatedAt(Instant.now());
        indexRepository.save(index);

        auditLogService.log(null, null, "system", "REPO_INDEX_INCREMENTAL",
                null, IndexStatus.INCREMENTAL.name(),
                Map.of("repoId", repoId, "added", added, "modified", modified, "deleted", deleted));
        log.info("仓库 {} 增量更新：+{} ~{} -{}（来源 {}）", repoId, added, modified, deleted, changeLog.getSource());
        return savedLog;
    }

    // ---------- 查询 ----------

    /** 当前索引状态（无索引时返回瞬态 {@code NOT_INDEXED}）。 */
    public RepoMemoryIndex indexStatus(Long repoId) {
        repoService.getOrThrow(repoId);
        return indexRepository.findFirstByRepoIdOrderByCreatedAtDesc(repoId).orElseGet(() -> {
            RepoMemoryIndex idx = new RepoMemoryIndex();
            idx.setRepoId(repoId);
            idx.setStatus(IndexStatus.NOT_INDEXED);
            idx.setLevel(IndexLevel.MODULE);
            idx.setEmbeddingMode(EmbeddingMode.KEYWORD);
            return idx;
        });
    }

    /** 增量变更记录（分页，倒序）。 */
    public List<RepoMemoryChangeLog> changeLogs(Long repoId, int page, int size) {
        repoService.getOrThrow(repoId);
        List<RepoMemoryChangeLog> all = changeLogRepository.findByRepoIdOrderByCreatedAtDesc(repoId);
        int p = Math.max(page, 0);
        int s = size <= 0 ? 20 : size;
        int from = Math.min(p * s, all.size());
        int to = Math.min(from + s, all.size());
        return new ArrayList<>(all.subList(from, to));
    }

    public long changeLogCount(Long repoId) {
        return changeLogRepository.findByRepoIdOrderByCreatedAtDesc(repoId).size();
    }

    /** 仓库片段（供测试与调试）。 */
    public List<RepoMemoryChunk> chunks(Long repoId) {
        return chunkRepository.findByRepoId(repoId);
    }

    // ---------- 内部：源码获取 ----------

    private record SourceFile(String path, String content) {
    }

    /** 变化文件（changeType：ADDED/MODIFIED/DELETED）。 */
    public record ChangedFile(String filePath, String changeType) {
    }

    /**
     * 取仓库源码树。
     *
     * <p>GitHub 与 GitLab 取源码包的方式不同（GitHub 走 {@code /zipball}），按 {@code repo.provider}
     * 选客户端；mock 判定也按平台各自的开关，避免「GitHub 仓库被 GitLab 的 mock 开关误判成演示数据」。</p>
     *
     * <p><b>样例树的条件是「演示 + 该平台客户端本身也是 mock」，两者缺一不可</b>：
     * 只看 {@code indexMock} 会让真实环境（默认 {@code index.mock=true}）把任何仓库都「索引」
     * 成内置样例工程——包括指向不存在项目的仓库。{@code indexMock} 的意图是「没有 GitLab 时
     * 也能演示」，<b>不能</b>覆盖「已经接了真实 GitLab」这个更强的意图。</p>
     *
     * @param repo  仓库
     * @param ref   分支/ref
     * @param token 读凭据（演示模式可空）
     * @return 源码文件清单
     */
    private List<SourceFile> sourceTree(Repo repo, String ref, String token) {
        if (demoTreeAllowed(repo)) {
            return sampleSourceTree();
        }
        byte[] archive = isGitHub(repo)
                ? gitHubApiClient.getProjectArchive(projectRef(repo), ref, "zip", token)
                : gitLabApiClient.getProjectArchive(projectRef(repo), ref, "zip", token);
        return unzip(archive);
    }

    /**
     * 是否允许返回内置样例源码树（仅演示链路）。
     *
     * @param repo 仓库
     * @return {@code index.mock=true} 且该平台的 API 客户端也在 mock
     */
    private boolean demoTreeAllowed(Repo repo) {
        return indexMock && providerMock(repo);
    }

    /** 该仓库对应托管平台的 API 客户端是否处于 mock 模式。 */
    private boolean providerMock(Repo repo) {
        return isGitHub(repo) ? gitHubConfig.isMock() : gitLabConfig.isMock();
    }

    private List<SourceFile> unzip(byte[] archive) {
        List<SourceFile> files = new ArrayList<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                byte[] buf = zis.readAllBytes();
                String path = stripTopDir(entry.getName());
                if (path.isBlank()) {
                    continue;
                }
                files.add(new SourceFile(path, new String(buf, StandardCharsets.UTF_8)));
            }
        } catch (Exception e) {
            throw new BusinessException(500, "仓库归档解包失败：" + e.getMessage());
        }
        return files;
    }

    /** 去掉归档顶层目录前缀（GitLab archive 形如 {project}-{sha}/{path}）。 */
    private String stripTopDir(String name) {
        String n = name.replace('\\', '/');
        int idx = n.indexOf('/');
        return idx < 0 ? n : n.substring(idx + 1);
    }

    /** 内置样例源码树（mock 模式）。 */
    private List<SourceFile> sampleSourceTree() {
        List<SourceFile> files = new ArrayList<>();
        files.add(new SourceFile("src/main/java/com/bank/order/pay/PayService.java",
                "package com.bank.order.pay;\n// 支付处理服务：负责支付下单、回调与对账\n"
                        + "public class PayService {\n    public void pay() {}\n}\n"));
        files.add(new SourceFile("src/main/java/com/bank/order/pay/PayController.java",
                "package com.bank.order.pay;\n// 支付接口：对外暴露支付 API\n"
                        + "public class PayController {\n    public void create() {}\n}\n"));
        files.add(new SourceFile("src/main/java/com/bank/order/settle/SettleService.java",
                "package com.bank.order.settle;\n// 结算服务：负责日终结算\n"
                        + "public class SettleService {\n    public void settle() {}\n}\n"));
        files.add(new SourceFile("src/main/java/com/bank/order/common/OrderConfig.java",
                "package com.bank.order.common;\n// 订单公共配置\npublic class OrderConfig {\n}\n"));
        files.add(new SourceFile("src/main/resources/schema.sql",
                "create table t_order (id bigint primary key, amount decimal(18,2));\n"));
        files.add(new SourceFile("README.md", "# order-backend\n订单服务，包含支付与结算模块。\n"));
        return files;
    }

    private String projectRef(Repo repo) {
        if (repo.getProjectId() != null && !repo.getProjectId().isBlank()) {
            return repo.getProjectId();
        }
        return repo.getRepoKey();
    }

    /** 该仓库是否托管在 GitHub（{@code provider} 为空/未知按 GitLab 处理，与实体默认值一致）。 */
    private boolean isGitHub(Repo repo) {
        return repo != null && "GITHUB".equalsIgnoreCase(
                repo.getProvider() == null ? "" : repo.getProvider().trim());
    }

    /**
     * 解析索引锚点 commit sha。
     *
     * <p><b>解析不到就失败，不返回占位符</b>：原来失败时 {@code return "HEAD"}，于是库里出现
     * {@code commitSha="HEAD"}、{@code indexObjectKey="…/HEAD/index.bin"}、{@code status=INDEXED}。
     * 这个 sha 不存在，任何以索引为依据的证据绑定都锚在一个不存在的提交上——而且界面显示
     * 「已索引」，看不出任何异常。宁可这一次索引失败，也不要留一条看起来成功的假记录。</p>
     *
     * @param repo   仓库
     * @param branch 分支
     * @param token  读凭据（演示模式可空）
     * @return 真实 commit sha（演示模式为稳定的 mock sha）
     * @throws BusinessException 分支不存在或上游查询异常
     */
    private String resolveCommit(Repo repo, String branch, String token) {
        if (providerMock(repo)) {
            // 演示模式：不联网，但也要给一个「稳定且显然非真实」的值，避免与真 sha 混淆
            return "mock" + Integer.toHexString((repo.getRepoKey() + "@" + branch).hashCode());
        }
        GitLabApiClient.BranchInfo bi;
        try {
            bi = isGitHub(repo)
                    ? gitHubApiClient.getBranch(projectRef(repo), branch, token)
                    : gitLabApiClient.getBranch(projectRef(repo), branch, token);
        } catch (Exception e) {
            log.warn("解析索引 commit 失败：repo={} branch={} cause={}", repo.getId(), branch, e.getMessage());
            throw new BusinessException(500, "解析索引 commit 失败：仓库「" + repo.getName()
                    + "」的分支「" + branch + "」查询异常（" + e.getMessage() + "）；未写入索引");
        }
        if (bi == null || !bi.exists() || bi.commitSha() == null || bi.commitSha().isBlank()) {
            throw new BusinessException(400, "解析索引 commit 失败：分支「" + branch + "」在 "
                    + projectRef(repo) + " 上不存在（未取到 commit sha）；请检查仓库默认分支配置。未写入索引");
        }
        return bi.commitSha();
    }

    /**
     * 取读凭据；真实模式下取不到直接失败（<b>不匿名请求</b>）。
     *
     * <p>演示模式（该平台客户端本身是 mock）不校验凭据：那种情况下压根没有出站请求，
     * 要求 token 只会让「本地演示」寸步难行，也报不出任何真实问题。</p>
     *
     * @param repo   仓库
     * @param userId 当前操作人（可空）
     * @param purpose 用途（进错误信息）
     * @return token（演示模式为 null）
     */
    private String readToken(Repo repo, Long userId, String purpose) {
        if (providerMock(repo)) {
            return null;
        }
        return tokenResolver.requireToken(repo, userId, purpose);
    }

    /** 默认分支必须存在且非空白，否则无法取源码。 */
    private String requireBranch(Repo repo) {
        String branch = repo.getDefaultBranch();
        if (branch == null || branch.isBlank()) {
            throw new BusinessException(400, "仓库「" + repo.getName() + "」未设置默认分支，无法建立索引");
        }
        return branch;
    }

    /**
     * 规范化调用方传入的 commit 参数。
     *
     * @param commit 调用方传入值
     * @return 可用 sha；空/空白/字面量 {@code HEAD} 一律返回 null（表示「请去解析真实 sha」）
     */
    private String normalizeCommitParam(String commit) {
        if (commit == null || commit.isBlank() || "HEAD".equalsIgnoreCase(commit.trim())) {
            return null;
        }
        return commit.trim();
    }

    // ---------- 内部：解析与片段 ----------

    private RepoMemoryChunk parseChunk(Repo repo, String commit, EmbeddingMode mode,
                                       SourceFile file, RepoMemoryChunk reuse) {
        RepoMemoryChunk chunk = reuse == null ? new RepoMemoryChunk() : reuse;
        if (chunk.getId() == null) {
            chunk.setId(idGenerator.nextId());
        }
        chunk.setRepoId(repo.getId());
        chunk.setFilePath(file.path());
        String modulePath = modulePathOf(file.path());
        chunk.setModulePath(modulePath);
        String symbol = symbolOf(file.content());
        chunk.setSymbolName(symbol);
        chunk.setChunkType(chunkTypeOf(file.path(), symbol));
        chunk.setSummary(summaryOf(file, modulePath, symbol));
        chunk.setKeywords(keywordsOf(file, modulePath, symbol));
        chunk.setContentHash(sha256(file.content()));
        if (mode == EmbeddingMode.VECTOR) {
            String vectorRef = "repo-memory/" + repo.getRepoKey() + "/" + commit
                    + "/vec/" + sanitize(file.path()) + ".bin";
            byte[] bytes = VectorRetrievalStrategy.encodeVector(
                    VectorRetrievalStrategy.embed(chunk.getSummary() + " " + chunk.getKeywords()));
            chunk.setVectorRef(storageService.store(bytes, vectorRef));
        } else {
            chunk.setVectorRef(null);
        }
        chunk.setUpdatedAt(Instant.now());
        return chunk;
    }

    /** 模块/包路径推导。 */
    private String modulePathOf(String path) {
        String p = path.replace('\\', '/');
        String prefix = "src/main/java/";
        if (p.startsWith(prefix)) {
            String rel = p.substring(prefix.length());
            int slash = rel.lastIndexOf('/');
            return slash <= 0 ? null : rel.substring(0, slash).replace('/', '.');
        }
        prefix = "src/test/java/";
        if (p.startsWith(prefix)) {
            String rel = p.substring(prefix.length());
            int slash = rel.lastIndexOf('/');
            return slash <= 0 ? null : rel.substring(0, slash).replace('/', '.');
        }
        int slash = p.lastIndexOf('/');
        return slash <= 0 ? null : p.substring(0, slash);
    }

    private String symbolOf(String content) {
        Matcher m = SYMBOL.matcher(content);
        return m.find() ? m.group(1) : null;
    }

    private String chunkTypeOf(String path, String symbol) {
        String p = path.toLowerCase(Locale.ROOT);
        if (p.endsWith(".sql")) {
            return "SQL";
        }
        if (p.endsWith(".java")) {
            return (symbol != null && symbol.endsWith("Controller")) ? "API" : "CLASS";
        }
        if (p.endsWith(".yml") || p.endsWith(".yaml") || p.endsWith(".properties") || p.endsWith(".xml")) {
            return "CONFIG";
        }
        return "CONFIG";
    }

    private String summaryOf(SourceFile file, String modulePath, String symbol) {
        String comment = firstComment(file.content());
        StringBuilder sb = new StringBuilder();
        if (symbol != null) {
            sb.append("符号 ").append(symbol);
        } else {
            sb.append("文件 ").append(file.path());
        }
        if (modulePath != null) {
            sb.append("，位于模块 ").append(modulePath);
        }
        if (comment != null) {
            sb.append("：").append(comment);
        }
        String s = sb.toString();
        return s.length() > 2000 ? s.substring(0, 2000) : s;
    }

    private String firstComment(String content) {
        for (String line : content.split("\n")) {
            String t = line.trim();
            if (t.startsWith("//")) {
                return t.substring(2).trim();
            }
        }
        return null;
    }

    private String keywordsOf(SourceFile file, String modulePath, String symbol) {
        Set<String> kw = new LinkedHashSet<>();
        for (String seg : file.path().split("[/\\\\.]")) {
            if (!seg.isBlank()) {
                kw.add(seg.toLowerCase(Locale.ROOT));
            }
        }
        if (symbol != null) {
            kw.add(symbol.toLowerCase(Locale.ROOT));
            for (String w : symbol.split("(?<=\\p{Ll})(?=\\p{Lu})")) {
                if (w.length() >= 2) {
                    kw.add(w.toLowerCase(Locale.ROOT));
                }
            }
        }
        if (modulePath != null) {
            for (String seg : modulePath.split("\\.")) {
                kw.add(seg.toLowerCase(Locale.ROOT));
            }
        }
        String comment = firstComment(file.content());
        if (comment != null) {
            for (String w : comment.split("[\\s，,。；;：:、]+")) {
                if (w.length() >= 2) {
                    kw.add(w.toLowerCase(Locale.ROOT));
                }
            }
        }
        String joined = String.join(" ", kw);
        return joined.length() > 1000 ? joined.substring(0, 1000) : joined;
    }

    private String sanitize(String path) {
        return path.replace('\\', '_').replace('/', '_').replaceAll("[^A-Za-z0-9_.\\-]", "_");
    }

    // ---------- 内部：派生变更 ----------

    private List<ChangedFile> deriveChanges(Long repoId, Map<String, String> contentByPath) {
        Map<String, String> existing = new HashMap<>();
        for (RepoMemoryChunk c : chunkRepository.findByRepoId(repoId)) {
            if (c.getFilePath() != null) {
                existing.put(c.getFilePath(), c.getContentHash());
            }
        }
        List<ChangedFile> changes = new ArrayList<>();
        for (Map.Entry<String, String> e : contentByPath.entrySet()) {
            String hash = sha256(e.getValue());
            if (!existing.containsKey(e.getKey())) {
                changes.add(new ChangedFile(e.getKey(), ADDED));
            } else if (!hash.equals(existing.get(e.getKey()))) {
                changes.add(new ChangedFile(e.getKey(), MODIFIED));
            }
        }
        for (String path : existing.keySet()) {
            if (!contentByPath.containsKey(path)) {
                changes.add(new ChangedFile(path, DELETED));
            }
        }
        return changes;
    }

    private List<ChangedFile> normalize(List<ChangedFile> in) {
        List<ChangedFile> out = new ArrayList<>();
        for (ChangedFile cf : in) {
            if (cf == null || cf.filePath() == null || cf.filePath().isBlank()) {
                continue;
            }
            String type = cf.changeType() == null ? MODIFIED : cf.changeType().trim().toUpperCase(Locale.ROOT);
            if (!ADDED.equals(type) && !MODIFIED.equals(type) && !DELETED.equals(type)) {
                type = MODIFIED;
            }
            out.add(new ChangedFile(cf.filePath(), type));
        }
        return out;
    }

    // ---------- 内部：通用 ----------

    private RepoMemoryIndex currentOrNew(Long repoId) {
        return indexRepository.findFirstByRepoIdOrderByCreatedAtDesc(repoId).orElseGet(() -> {
            RepoMemoryIndex idx = new RepoMemoryIndex();
            idx.setRepoId(repoId);
            idx.setCreatedAt(Instant.now());
            return idx;
        });
    }

    private Map<String, Object> metaOf(Repo repo, String commit, int fileCount,
                                       Set<String> modules, Map<String, Integer> langDist) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("repoKey", repo.getRepoKey());
        meta.put("commit", commit);
        meta.put("fileCount", fileCount);
        meta.put("moduleTree", new ArrayList<>(modules));
        meta.put("languages", langDist);
        meta.put("generatedAt", Instant.now().toString());
        return meta;
    }

    private byte[] buildIndexBlob(Repo repo, String commit, List<SourceFile> tree,
                                  List<RepoMemoryChunk> chunks) {
        Map<String, Object> blob = new LinkedHashMap<>();
        blob.put("repoKey", repo.getRepoKey());
        blob.put("commit", commit);
        blob.put("fileCount", tree.size());
        blob.put("chunkCount", chunks.size());
        blob.put("generatedAt", Instant.now().toString());
        return JsonUtil.toJson(blob).getBytes(StandardCharsets.UTF_8);
    }

    private void saveInBatches(List<RepoMemoryChunk> chunks) {
        int size = batchSize <= 0 ? 500 : batchSize;
        for (int i = 0; i < chunks.size(); i += size) {
            chunkRepository.saveAll(chunks.subList(i, Math.min(i + size, chunks.size())));
        }
    }

    private String language(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        if (p.endsWith(".java")) return "java";
        if (p.endsWith(".sql")) return "sql";
        if (p.endsWith(".ts") || p.endsWith(".tsx")) return "ts";
        if (p.endsWith(".js") || p.endsWith(".jsx")) return "js";
        if (p.endsWith(".xml")) return "xml";
        if (p.endsWith(".md")) return "markdown";
        return "other";
    }

    private String sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("计算内容哈希失败: " + e.getMessage(), e);
        }
    }
}
