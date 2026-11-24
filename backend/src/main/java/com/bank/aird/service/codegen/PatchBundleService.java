package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.CodeGenFile;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Repo;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.entity.Requirement;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.GitLabSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 路径C 形态1：导出补丁包（{@code POST /code-gen/tasks/{id}/patch-bundle}）。
 *
 * <h3>产物形状</h3>
 * <pre>
 * README.md              你该敲的命令
 * COMMIT_MSG.txt         建议的提交信息
 * manifest.json          {taskId, repoId, baseRef, baseSha, branch, files:[{path,sha256,changeHint}]}
 * files/&lt;path&gt;           完整文件内容（原样）
 * patches/&lt;path&gt;.patch   unified diff（相对基线）
 * </pre>
 *
 * <h3>三条不许走捷径的地方</h3>
 * <ol>
 *   <li><b>新增还是修改，由"基线有没有这个文件"决定，不由 change_hint 决定</b>。
 *       {@code change_hint} 是模型说的，会在三处出错（模型把改文件说成 CREATE、索引不可用时
 *       只能按声明走、基线未记录）。若把已有文件当新增，{@code git apply} 会拒绝：
 *       {@code error: <path>: already exists in working directory}——它<b>不会</b>覆盖原文件。
 *       防护照做（判据不能靠"工具会拦"），但理由要说准：后果不是"沉默地丢数据"，
 *       而是<b>打不上</b>；而人看到一条 git 报错，多半会以为补丁包坏了，转头来找平台重下。</li>
 *   <li><b>基线读不到（非 404）就失败，不降级成"按新增生成"</b>。5xx 与 401 都是"这次没读到"，
 *       不是"基线里没有"；按新增生成会产出一个人根本应用不上去的包，而错误信息是一条 5xx——
 *       两件事叠在一起，排查会一路跑到权限上去。</li>
 *   <li><b>二进制不导出、也不静默少一个文件</b>：直接 409 并列出路径。少一个文件的包，
 *       人 apply 完得到的是一棵缺文件的树，而 P3 会判"缺失"——那时人已经提交完了。</li>
 * </ol>
 *
 * <p><b>与 P3 的关系</b>：README 里明说"平台随后会核对内容是否一致"。这不是吓唬人——
 * 回查会按 manifest 逐文件比 sha256，改一个字节都会如实报出来。</p>
 */
@Service
public class PatchBundleService {

    private static final Logger log = LoggerFactory.getLogger(PatchBundleService.class);

    /** zip 内固定文件名。 */
    static final String README = "README.md";
    static final String COMMIT_MSG = "COMMIT_MSG.txt";
    static final String MANIFEST = "manifest.json";

    /**
     * 导出结果。
     *
     * @param zip       zip 字节
     * @param fileName  建议文件名
     * @param fileCount 产物文件数（不含删除项）
     * @param patchCount 补丁数
     * @param newFiles  新增文件数
     * @param modified  修改文件数
     * @param deleted   删除文件数
     */
    public record Bundle(byte[] zip, String fileName, int fileCount, int patchCount,
                         int newFiles, int modified, int deleted) {
    }

    private final CodeGenTaskRepository codeGenTaskRepository;
    private final RequirementRepository requirementRepository;
    private final RepoRepository repoRepository;
    private final GeneratedFileStore fileStore;
    private final GitLabSyncService gitLabSyncService;
    private final AuditLogService auditLogService;
    private final RepoReadAccess readAccess;

    public PatchBundleService(CodeGenTaskRepository codeGenTaskRepository,
                              RequirementRepository requirementRepository,
                              RepoRepository repoRepository,
                              GeneratedFileStore fileStore,
                              GitLabSyncService gitLabSyncService,
                              AuditLogService auditLogService,
                              RepoReadAccess readAccess) {
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.requirementRepository = requirementRepository;
        this.repoRepository = repoRepository;
        this.fileStore = fileStore;
        this.gitLabSyncService = gitLabSyncService;
        this.auditLogService = auditLogService;
        this.readAccess = readAccess;
    }

    /**
     * 这个任务有没有可导出的素材（V42 里有没有行）。
     *
     * <p><b>为什么需要它，而不是让前端按状态猜</b>：路径C 的任务停在 <b>BLOCKED</b>（身份阻断），
     * 而 BLOCKED 同时也是模式B 的「阻断」态——同名不同义。按状态决定"要不要显示下载按钮"，
     * 会在 V42 之前的老任务上画出一个<b>必然 409</b> 的按钮，又在真正该显示的场景里看心情出现。
     * 判据只能是"库里到底有没有产物"。</p>
     *
     * <p>任务数很少（一次生成一个仓库一条），这里多一次 count 换来的是界面不再说谎。</p>
     *
     * @param taskId 任务
     * @return true = 有落库产物，可以导出补丁包
     */
    public boolean hasArtifacts(Long taskId) {
        return taskId != null && fileStore.countByTask(taskId) > 0;
    }

    /**
     * 生成补丁包。
     *
     * @param taskId 任务
     * @param actorUserId 操作人（读基线时用他本人的读凭据；私有仓库靠它才读得到）
     * @param actorName 操作人（审计留痕）
     * @return 导出结果
     */
    public Bundle export(Long taskId, Long actorUserId, String actorName) {
        CodeGenTask task = codeGenTaskRepository.findById(taskId)
                .orElseThrow(() -> BusinessException.notFound("代码生成任务不存在: " + taskId));
        List<CodeGenFile> files = fileStore.listByTask(taskId);
        if (files.isEmpty()) {
            // 说清是"没有素材"而不是"导出失败"：V42 之前的任务确实没落库
            throw BusinessException.conflict("该任务没有落库的生成产物（V42 之前的历史任务，或生成未产出），"
                    + "无法导出补丁包。请重新生成一次后再下载。");
        }
        List<String> binaries = new ArrayList<>();
        for (CodeGenFile f : files) {
            if (GeneratedFileStore.BINARY_UNSUPPORTED.equals(f.getChangeHint())) {
                binaries.add(f.getFilePath());
            }
        }
        if (!binaries.isEmpty()) {
            throw BusinessException.conflict("产物包含二进制文件，补丁包只支持文本：" + String.join("、", binaries)
                    + "。这些文件无法进补丁包，回查也不会为它们判失败（平台不保存其内容，比不了）。"
                    + "请手工处理这些文件后自行提交，其余文本文件可重新生成一次再导出。");
        }

        Requirement requirement = requirementRepository.findById(task.getRequirementId()).orElse(null);
        Repo repo = task.getRepoId() == null ? null : repoRepository.findById(task.getRepoId()).orElse(null);
        // 【P6-2 入口门禁】读基线前先确认有凭据。没有凭据 = 匿名请求 = 私有库一律 404，
        // 而 404 在下面会被解释成"基线里没有这个文件"→ 所有修改项都按新增生成 →
        // git apply 报 `already exists in working directory`，人拿着一个打不上的包不知所措。
        // 这里 502「查不了」，一个文件都不猜。
        String readToken = readAccess.requireToken(repo, actorUserId, "导出补丁包（读基线判断新增/修改）");
        String baseRef = resolveBaseRef(task, repo);
        // 【P8-2】进循环前先把**基线 commit 解析一次**。这是比"单文件 404"更强的信号：
        // 基线解析得出来，才谈得上"这个文件在基线里存不存在"；解析不出来，下面每个文件的
        // 404 都无法区分"文件没有"与"整个基线读不了"——那正是"静默丢掉删除项"的根因。
        assertBaseResolved(task, repo, baseRef, readToken);

        List<ManifestFile> manifestFiles = new ArrayList<>();
        Map<String, byte[]> entries = new LinkedHashMap<>();
        int fileCount = 0;
        int newFiles = 0;
        int modified = 0;
        int deleted = 0;

        for (CodeGenFile file : files) {
            String path = safePath(file.getFilePath());
            BaselineLookup baseline = readBaseline(task, baseRef, path, actorUserId);
            String oldContent = baseline.content();
            boolean isDelete = "delete".equalsIgnoreCase(file.getChangeHint());
            String newContent = isDelete ? null : file.getContent();

            if (isDelete && baseline.kind() == BaselineKind.ABSENT) {
                // 基线里确实没有这个文件（基线 commit 已解析成功，所以这个 404 是权威的）：
                // 删除无意义，也会让补丁无法 apply。
                // **但 manifest 里要保留这一项（diffKind=absent）**：导出包少一项，人就少知道一件事，
                // 而"模型说要删、基线里本来就没有"本身是需要留痕的事实。
                log.info("删除项在基线中不存在该文件，无需删除：taskId={} path={} baseRef={}", taskId, path, baseRef);
                manifestFiles.add(new ManifestFile(path, file.getSha256(), file.getChangeHint(), ABSENT));
                continue;
            }
            if (isDelete) {
                deleted++;
            } else if (baseline.kind() == BaselineKind.ABSENT) {
                newFiles++;
                fileCount++;
            } else {
                modified++;
                fileCount++;
            }
            if (!isDelete) {
                // 既不是删除项、内容又是 null：这是库里的一条不自洽的行（正常只可能是 BINARY_UNSUPPORTED，
                // 而那种行在上面已经整包 409 了）。以前这里直接 NPE → 500，页面只说"服务器错误"。
                if (newContent == null) {
                    throw BusinessException.conflict("产物内容缺失（" + path + "）：既不是删除项，也没有内容，"
                            + "无法生成补丁。请重新生成一次后再导出。");
                }
                entries.put("files/" + path, newContent.getBytes(StandardCharsets.UTF_8));
            }
            entries.put("patches/" + path + ".patch",
                    UnifiedDiff.build(path, oldContent, newContent).getBytes(StandardCharsets.UTF_8));
            manifestFiles.add(new ManifestFile(path, file.getSha256(), file.getChangeHint(),
                    isDelete ? "delete" : (baseline.kind() == BaselineKind.ABSENT ? "new" : "modified")));
        }

        if (manifestFiles.isEmpty()) {
            // P8-3：这句只在"确实没有可导出的差异"时出现。读不到基线是另一条路径（502，上面就抛了），
            // 绝不共用这句话——否则人拿着"没有差异"去查生成，而问题其实在读取。
            throw BusinessException.conflict("该任务的产物在基线里既没有差异、也没有需要说明的删除项（全部为空操作），"
                    + "无需补丁包。");
        }

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("taskId", task.getId());
        manifest.put("repoId", task.getRepoId());
        manifest.put("baseRef", task.getBaseRef());
        manifest.put("baseSha", task.getBaseSha());
        manifest.put("branch", task.getBranchName());
        manifest.put("files", manifestFiles);

        entries.put(README, readme(task, requirement, repo, baseRef, manifestFiles).getBytes(StandardCharsets.UTF_8));
        entries.put(COMMIT_MSG, commitMessage(task, requirement, manifestFiles).getBytes(StandardCharsets.UTF_8));
        entries.put(MANIFEST, JsonUtil.toJson(manifest).getBytes(StandardCharsets.UTF_8));

        byte[] zip = zip(entries);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("taskId", String.valueOf(taskId));
        detail.put("files", String.valueOf(fileCount));
        detail.put("patches", String.valueOf(manifestFiles.size()));
        detail.put("newFiles", String.valueOf(newFiles));
        detail.put("modified", String.valueOf(modified));
        detail.put("deleted", String.valueOf(deleted));
        auditLogService.log(task.getRequirementId(), actorUserId, actorName, "PATCH_BUNDLE_EXPORT",
                null, null, detail);

        return new Bundle(zip, "patch-bundle-task-" + taskId + ".zip", fileCount, manifestFiles.size(),
                newFiles, modified, deleted);
    }

    // ---------- 内部 ----------

    /** manifest 里的一行。 */
    record ManifestFile(String path, String sha256, String changeHint, String diffKind) {
    }

    /** 删除项在基线里本来就不存在时的 {@code diffKind}（P8-2）。 */
    static final String ABSENT = "absent";

    /**
     * 基线读取的<b>三态</b>。
     *
     * <p>这一批缺陷的共同根因就是"一个 {@code null} 两个含义"：原来 {@code readBaseline} 返回
     * {@code String null}，既表示"基线里没有这个文件"（权威结论），又表示"读不到"（未知）。
     * 两者在下游被当成同一件事，于是删除项被静默丢掉、诊断文案还告诉人"没有可导出的差异"。</p>
     *
     * <p><b>本判定成立的前提（写在这里，是为了让下一个人在正确的地方重审）</b>：
     * 它依赖目标平台<b>不存在文件级权限</b>——能解析 commit，就说明凭据对该仓库有读权限，
     * 因此单文件 404 只能是"该 {@code ref} 上没有这个文件"。
     * <b>若将来接入做文件级鉴权的平台，或有中间代理会改写 404</b>，此判定必须重审：
     * {@link #READ_FAILED} 只覆盖到"**commit 都解析不出来**"这一层，它<b>不</b>覆盖
     * "commit 能解析、但某个文件被单独拒绝"的情形。</p>
     *
     * <p>为什么不做"抽样反证"（连续两次 404 后读一次仓库根目录）：那只是把一个启发式换成另一个，
     * 根目录可读时结论不变、不可读时又要重新判断"是权限还是空目录"，递归回同一个问题，
     * 还多打一次网络。前提写清楚了，重审点就存在了。</p>
     */
    enum BaselineKind { PRESENT, ABSENT, READ_FAILED }

    /** 一次基线读取的结果。{@code READ_FAILED} 不会往下传（就地抛 502）。 */
    record BaselineLookup(BaselineKind kind, String content) {
        static BaselineLookup found(String content) {
            return new BaselineLookup(BaselineKind.PRESENT, content);
        }

        static BaselineLookup absent() {
            return new BaselineLookup(BaselineKind.ABSENT, null);
        }
    }

    /**
     * 基线 commit 能否解析——进循环之前问一次。
     *
     * <p><b>为什么这一问能定性质</b>：基线解析得出来，说明凭据对该仓库有效、这个 ref 真实存在；
     * 那么下面单文件的 404 就只可能是"基线里确实没有这个文件"。解析不出来时，单文件 404
     * 无法区分"文件没有"和"整个基线读不了"，此时任何"跳过"都是在猜测。</p>
     *
     * @param task        任务
     * @param repo        仓库（可空：空则无基线可比）
     * @param baseRef     基线 ref（可空）
     * @param readToken   读凭据（与逐文件读取用同一把钥匙，见 {@link RepoReadAccess#requireToken}）
     * @throws BusinessException 502：基线解析不出来
     */
    private void assertBaseResolved(CodeGenTask task, Repo repo, String baseRef, String readToken) {
        if (repo == null || baseRef == null || baseRef.isBlank()) {
            // 没有记录基线：本就没有可比对象，全部按新增处理（README 里已如实写清这一条）
            return;
        }
        GitLabApiClient.CommitInfo base;
        try {
            base = gitLabSyncService.getCommit(repo, baseRef, readToken);
        } catch (RuntimeException e) {
            throw new BusinessException(502, baselineUnreadableReason(task, baseRef, null, e.getMessage()));
        }
        if (base == null || !base.exists()) {
            throw new BusinessException(502, baselineUnreadableReason(task, baseRef, null,
                    "基线 " + baseRef + " 无法解析（仓库读不到，或该基线不存在）"));
        }
    }

    /**
     * 「读不到基线」的说明。
     *
     * <p><b>为什么单独成句（P8-3）</b>：原来这条路复用的是「没有可导出的差异」，于是人拿着
     * "没有差异"去查生成，而真正的问题是读取失败——**修法完全不同**。这句话必须带上基线与被读的路径。</p>
     */
    private String baselineUnreadableReason(CodeGenTask task, String baseRef, String path, String cause) {
        return "读不到基线内容（任务 " + task.getId() + "，基线 " + baseRef
                + (path == null ? "" : "，文件 " + path) + "）：" + (cause == null ? "未知原因" : cause)
                + "。无法判断这些文件是新增、修改还是删除，因此本次不导出补丁包——"
                + "这不是「没有差异」，请确认凭据对该仓库有效、基线仍存在后重试。";
    }

    /**
     * 读基线内容（<b>三态</b>）。
     *
     * @return {@link BaselineKind#PRESENT}（拿到内容）/ {@link BaselineKind#ABSENT}（基线里确实没有）
     * @throws BusinessException 502：读失败（{@link BaselineKind#READ_FAILED} 就地抛出，绝不降级成新增）
     */
    private BaselineLookup readBaseline(CodeGenTask task, String ref, String path, Long actorUserId) {
        if (task.getRepoId() == null || ref == null || ref.isBlank()) {
            // 没有记录基线：无可比对象，按新增处理（与 README 的说明一致）
            return BaselineLookup.absent();
        }
        try {
            String content = gitLabSyncService.getFileContent(task.getRepoId(), ref, path, actorUserId);
            if (content == null) {
                // 走到这里说明基线 commit 已经在 assertBaseResolved 里解析成功过，
                // 所以这个 404 是权威的"基线里没有这个文件"
                return BaselineLookup.absent();
            }
            return BaselineLookup.found(content);
        } catch (BusinessException e) {
            if (e.getCode() == 404) {
                return BaselineLookup.absent();
            }
            throw new BusinessException(502, baselineUnreadableReason(task, ref, path, e.getMessage()));
        } catch (RuntimeException e) {
            throw new BusinessException(502, baselineUnreadableReason(task, ref, path, e.getMessage()));
        }
    }

    /** 基线 ref：优先 base_sha（分支切出来的那个点），退化到 base_ref / 默认分支。 */
    private String resolveBaseRef(CodeGenTask task, Repo repo) {
        if (task.getBaseSha() != null && !task.getBaseSha().isBlank()) {
            return task.getBaseSha();
        }
        if (task.getBaseRef() != null && !task.getBaseRef().isBlank()) {
            return task.getBaseRef();
        }
        return repo == null ? null : repo.getDefaultBranch();
    }

    /**
     * 路径清洗：统一正斜杠，拒绝绝对路径与 {@code ..}（zip 里被塞进 ../ 会写到工作目录外）。
     *
     * <p><b>归一化不在这里实现</b>：交给 {@link PathNorm}（对账侧也用同一份）。这里只保留
     * "会抛"这层语义——比对侧拿到一个诡异路径不该炸，而导出侧必须挡住。</p>
     */
    static String safePath(String raw) {
        return PathNorm.checked(raw);
    }

    private byte[] zip(Map<String, byte[]> entries) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        } catch (IOException e) {
            throw new IllegalStateException("生成补丁包（zip）失败：" + e.getMessage(), e);
        }
        return out.toByteArray();
    }

    private String commitMessage(CodeGenTask task, Requirement requirement, List<ManifestFile> files) {
        String code = requirement == null ? String.valueOf(task.getRequirementId()) : requirement.getCode();
        String title = requirement == null ? "代码生成产物" : requirement.getTitle();
        return "feat(" + code + "): " + title + "\n\n"
                + "平台生成，路径C 人工提交。\n"
                + "任务: " + task.getId() + "\n"
                + "分支: " + task.getBranchName() + "\n"
                + "文件: " + files.size() + " 个（见 manifest.json）\n";
    }

    private String readme(CodeGenTask task, Requirement requirement, Repo repo,
                          String baseRef, List<ManifestFile> files) {
        String branch = task.getBranchName() == null ? "feature/<你的分支>" : task.getBranchName();
        String base = baseRef == null ? "<基线未记录：" + (task.getBaseRef() == null ? "未知" : task.getBaseRef()) + ">"
                : baseRef;
        StringBuilder sb = new StringBuilder();
        sb.append("# 补丁包（路径C：平台生成、你本地提交）\n\n");
        sb.append("任务：").append(task.getId())
                .append("　需求：").append(requirement == null ? "-" : requirement.getCode() + " " + requirement.getTitle())
                .append("\n");
        sb.append("仓库：").append(repo == null ? "-" : repo.getRepoKey())
                .append("　分支：").append(branch)
                .append("　基线：").append(base).append("\n\n");
        // 计数必须分口径：absent 项算进"文件数"会让人以为有个文件要处理。
        // 也不能只在总数后面加个括号了事——人读到"共 N 个文件"就停了，后面的括号不会再看。
        long absentCount = files.stream().filter(f -> ABSENT.equals(f.diffKind())).count();
        java.util.List<String> parts = new java.util.ArrayList<>();
        int newCount = (int) files.stream().filter(f -> "new".equals(f.diffKind())).count();
        int modifiedCount = (int) files.stream().filter(f -> "modified".equals(f.diffKind())).count();
        int deleteCount = (int) files.stream().filter(f -> "delete".equals(f.diffKind())).count();
        if (newCount > 0) {
            parts.add(newCount + " 个新增");
        }
        if (modifiedCount > 0) {
            parts.add(modifiedCount + " 个修改");
        }
        if (deleteCount > 0) {
            parts.add(deleteCount + " 个删除");
        }
        if (absentCount > 0) {
            parts.add(absentCount + " 个在基线中不存在（diffKind=absent，**无需处理**）");
        }
        sb.append("共 ").append(files.size()).append(" 项")
                .append(parts.isEmpty() ? "。" : "：" + String.join("、", parts) + "。").append("\n\n");

        if (absentCount > 0) {
            // 放在最前面：人打开 README 第一眼就该知道"有一项不用管"，
            // 否则他会照着「做法二」去找一个根本不存在的文件删掉（这正是定 absent 这个值时要避免的动作）。
            sb.append("## 先看这里：有 ").append(absentCount).append(" 项「无需处理」\n\n");
            sb.append("`manifest.json` 里 `diffKind=absent` 的条目，是**模型声明要删除、")
                    .append("但平台在基线 ").append(base).append(" 里没有找到**的文件。\n");
            sb.append("**你什么都不用做，也不要在本机去找这个文件删**——它本来就不存在。\n\n");
            for (ManifestFile f : files) {
                if (ABSENT.equals(f.diffKind())) {
                    sb.append("- `").append(f.path()).append("`：该文件在基线中不存在，无需删除")
                            .append("（模型声明要删，平台未在基线中找到）\n");
                }
            }
            sb.append("\n");
        }

        sb.append("## 做法一（推荐）：打补丁\n\n");
        sb.append("```bash\n");
        sb.append("git fetch origin\n");
        sb.append("git checkout -b ").append(branch).append(' ').append(base).append('\n');
        sb.append("git -c core.autocrlf=false apply --check patches/*.patch   # 先干跑一遍，确认能打上\n");
        sb.append("git -c core.autocrlf=false apply patches/*.patch\n");
        sb.append("git add -A && git commit -F COMMIT_MSG.txt\n");
        sb.append("git push -u origin ").append(branch).append('\n');
        sb.append("```\n\n");
        sb.append("> **`-c core.autocrlf=false` 不能省。** Windows 上 git 默认 `core.autocrlf=true`，\n");
        sb.append("> 提交时会把行尾换成 CRLF（或反过来）——落进仓库的内容就与包里的不一致了，\n");
        sb.append("> 回查会判「被改动」。那时你是完全照着说明做对的，卡在的是 git 的换行策略。\n");
        sb.append("> 用 `-c` 只对这一次命令生效，**不要**去改全局配置（会影响你其它仓库）。\n\n");

        sb.append("## 做法二：直接拷文件\n\n");
        sb.append("把 `files/` 下的内容按相对路径覆盖到工作区，再提交。这条更省事，但**不会**帮你处理\n");
        sb.append("删除项（`manifest.json` 里 `diffKind=delete` 的那些要自己 `git rm`）。\n");
        sb.append("`diffKind=absent` 的那些**不要动**：基线里本来就没有它们，删它等于删别人的东西。\n\n");
        sb.append("> 这条同样要留意行尾：如果你的编辑器/git 会把 LF 换成 CRLF，回查会判「被改动」。\n");
        sb.append("> 提交前可以用 `git -c core.autocrlf=false add -A` 保持一致。\n\n");

        sb.append("## 提交之后\n\n");
        sb.append("回到平台点「回查」。平台会按 `manifest.json` 逐文件核对分支上的内容 sha256：\n");
        sb.append("**改一个字节（包括行尾 CRLF/LF 差异）都会被判不一致**，并列出具体路径。\n");
        sb.append("请原样提交这份包里的内容，不要顺手格式化。\n\n");

        if (task.getBaseSha() == null || task.getBaseSha().isBlank()) {
            sb.append("> ⚠️ 本任务**没有记录基线 commit**，补丁是按 `").append(base)
                    .append("` 的当前内容生成的，可能与你的分支起点不一致；\n")
                    .append("> `git apply` 失败时请改用做法二，并自行确认改动范围。\n");
        }
        return sb.toString();
    }
}
