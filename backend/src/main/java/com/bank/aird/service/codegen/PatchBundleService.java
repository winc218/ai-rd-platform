package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.CodeGenFile;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Repo;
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
        readAccess.assertReadable(repo, actorUserId, "导出补丁包（读基线判断新增/修改）");
        String baseRef = resolveBaseRef(task, repo);

        List<ManifestFile> manifestFiles = new ArrayList<>();
        Map<String, byte[]> entries = new LinkedHashMap<>();
        int fileCount = 0;
        int newFiles = 0;
        int modified = 0;
        int deleted = 0;

        for (CodeGenFile file : files) {
            String path = safePath(file.getFilePath());
            String oldContent = readBaseline(task, baseRef, path, actorUserId);
            boolean isDelete = "delete".equalsIgnoreCase(file.getChangeHint());
            String newContent = isDelete ? null : file.getContent();

            if (isDelete && oldContent == null) {
                // 基线里本来就没有这个文件：删除无意义，也会让补丁无法 apply。如实跳过并在 manifest 里不出现。
                // 注意这里**不是**"读不到"：入口已经有凭据门禁（RepoReadAccess），且 404 只在有凭据时
                // 才被解释成"文件不存在"，所以走到这里就真的是"基线里没有它"。
                log.info("删除项在基线中不存在该文件，无需删除：taskId={} path={} baseRef={}", taskId, path, baseRef);
                continue;
            }
            if (isDelete) {
                deleted++;
            } else if (oldContent == null) {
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
                    isDelete ? "delete" : (oldContent == null ? "new" : "modified")));
        }

        if (manifestFiles.isEmpty()) {
            throw BusinessException.conflict("该任务的产物在基线中没有可导出的差异（全部为空操作），无需补丁包。");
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

    /**
     * 读基线内容。
     *
     * @return 基线里没有该文件 → {@code null}（= 新增）；读失败 → 抛（<b>不</b>降级成新增）
     */
    private String readBaseline(CodeGenTask task, String ref, String path, Long actorUserId) {
        if (task.getRepoId() == null || ref == null || ref.isBlank()) {
            return null;
        }
        try {
            return gitLabSyncService.getFileContent(task.getRepoId(), ref, path, actorUserId);
        } catch (BusinessException e) {
            if (e.getCode() == 404) {
                return null;
            }
            throw new BusinessException(502, "读取基线内容失败（" + path + "）：" + e.getMessage()
                    + "。补丁包不能只按「新增文件」生成——那样打上去会失败"
                    + "（git apply 会报 already exists in working directory），人拿到的就是一份打不上的包。");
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

    /** 路径清洗：统一正斜杠，拒绝绝对路径与 {@code ..}（zip 里被塞进 ../ 会写到工作目录外）。 */
    static String safePath(String raw) {
        if (raw == null || raw.isBlank()) {
            throw BusinessException.conflict("产物路径为空，无法导出");
        }
        String p = raw.replace('\\', '/').trim();
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        // 按段判 `..`，不是子串：`docs/v1..2/readme.md`、`a..b/X.java` 是合法文件名，
        // 子串判会把它们整包 409 并说"路径不可信"——那是在冤枉一个正常路径。
        // 真正的穿越由「段等于 ..」+ 绝对路径两条一起挡住（前面还有 ModelFilePathGate）。
        if (p.startsWith("/") || java.util.Arrays.asList(p.split("/", -1)).contains("..")) {
            throw BusinessException.conflict("产物路径不可信（" + raw + "），拒绝写入补丁包");
        }
        return p;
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
        sb.append("共 ").append(files.size()).append(" 个文件。\n\n");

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
        sb.append("删除项（`manifest.json` 里 `diffKind=delete` 的那些要自己 `git rm`）。\n\n");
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
