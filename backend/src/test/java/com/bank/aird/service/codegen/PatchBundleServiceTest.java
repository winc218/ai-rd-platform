package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.identity.RepoReadTokenResolver;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.repo.RepoService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

/**
 * P2 导出补丁包：<b>包里的东西要么能被 git 用，要么就是在骗人</b>。
 *
 * <p>四条判据都指向同一个风险：包长得很像那么回事，但人拿它一用就出事。</p>
 * <ol>
 *   <li><b>五类文件齐全</b>——少 README，人不知道该敲什么；少 manifest，P3 无从对账；</li>
 *   <li><b>manifest 的 sha256 == files/ 里的实际内容</b>——两处不一致，P3 会一直判"不一致"，
 *       而人照包里的内容提交了，会觉得平台在胡说；</li>
 *   <li><b>新增文件的 diff 从 {@code /dev/null} 起</b>——否则 git 会把它当成修改，
 *       在一个不存在的文件上改，报错还算好，最坏是把别的文件覆盖了；</li>
 *   <li><b>修改文件的 diff 能从基线 apply 成功</b>——这条用真 git 跑（{@code git apply --check}），
 *       不是"我看了一眼觉得对"。行尾与无尾换行都在这里见真章。</li>
 * </ol>
 */
@SpringBootTest
class PatchBundleServiceTest {

    private static final String BASE_SHA = "base1234567890base1234567890base12345678";
    private static final String BRANCH = "feature/REQ-BUNDLE";
    private static final String PATH_MODIFIED = "src/main/java/com/bank/gen/TransferService.java";
    private static final String PATH_NEW = "src/main/java/com/bank/gen/TransferController.java";

    /** 基线里已有的内容（末尾**没有**换行，专门挑 git 最挑的那种）。 */
    private static final String BASE_CONTENT = "package com.bank.gen;\n\npublic class TransferService {\n    void a() {}\n}";
    /** 平台生成的新内容（末尾有换行）。 */
    private static final String NEW_CONTENT = "package com.bank.gen;\n\npublic class TransferService {\n"
            + "    void a() {}\n\n    void b() {}\n}\n";
    private static final String NEW_FILE_CONTENT = "package com.bank.gen;\n\npublic class TransferController {\n}\n";

    @Autowired
    private PatchBundleService patchBundleService;
    @Autowired
    private GeneratedFileStore fileStore;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private RepoService repoService;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private IdGenerator idGenerator;

    @SpyBean
    private GitLabSyncService gitLabSyncService;
    /** P6-2：导出前先要读凭据；测试环境没有全局 Token，给个固定值（本类测的是包的内容）。 */
    @SpyBean
    private RepoReadTokenResolver tokenResolver;

    @org.junit.jupiter.api.BeforeEach
    void stubReadCredential() {
        doReturn("test-read-token").when(tokenResolver).requireToken(any(), any(), anyString());
        // P8-2：回查/导出都要先能解析出被验/基线 commit（解析不出来 = 整次「无法判定」）。
        // 本类验证的是对账逻辑，所以给一个"能解析"的桩；要验证解析失败的那条用例自己覆盖。
        doReturn(new GitLabApiClient.CommitInfo(true, BASE_SHA, "张开发", "x@abc-bank.com",
                "张开发", "x@abc-bank.com", "feat: x", 1, java.util.List.of()))
                .when(gitLabSyncService).getCommit(any(), anyString(), any());
    }

    // ---------- 判据①：五类文件齐全 ----------

    @Test
    @DisplayName("① zip 内含五类文件：README / COMMIT_MSG / manifest / files/ / patches/")
    void bundleHasAllFiveKinds() throws IOException {
        Fixture f = fixture("kinds");

        Map<String, byte[]> zip = unzip(patchBundleService.export(f.taskId(), 7L, "张开发").zip());

        assertTrue(zip.containsKey("README.md"), "缺 README：人不知道下一步该敲什么");
        assertTrue(zip.containsKey("COMMIT_MSG.txt"));
        assertTrue(zip.containsKey("manifest.json"));
        assertTrue(zip.containsKey("files/" + PATH_MODIFIED), "完整内容不能少");
        assertTrue(zip.containsKey("files/" + PATH_NEW));
        assertTrue(zip.containsKey("patches/" + PATH_MODIFIED + ".patch"));
        assertTrue(zip.containsKey("patches/" + PATH_NEW + ".patch"));

        String readme = new String(zip.get("README.md"), StandardCharsets.UTF_8);
        assertTrue(readme.contains("git -c core.autocrlf=false apply patches/*.patch"),
                "做法一要给出可复制的命令，且必须带 core.autocrlf=false：" + readme);
        assertTrue(readme.contains("core.autocrlf=true"),
                "要写清为什么：Windows 默认 autocrlf=true 会把行尾换掉，人照做也会被判不一致");
        assertTrue(readme.contains("git commit -F COMMIT_MSG.txt"));
        assertTrue(readme.contains("做法二"), "两条路都要给：补丁打不上时还有拷贝这条路");
        assertTrue(readme.contains("sha256"), "要写明平台会核对内容，别让人顺手格式化：" + readme);
        assertTrue(readme.contains(BRANCH), "分支名要写进去，否则人会开到别的分支上");
    }

    // ---------- 判据②：manifest 的 sha256 == files/ 实际内容 ----------

    @Test
    @DisplayName("② manifest.json 里每个 sha256 都等于 files/ 下同名文件的 sha256")
    void manifestMatchesPackedContent() throws IOException {
        Fixture f = fixture("manifest");

        Map<String, byte[]> zip = unzip(patchBundleService.export(f.taskId(), 7L, "张开发").zip());

        JsonNode manifest = new ObjectMapper().readTree(zip.get("manifest.json"));
        assertEquals(f.taskId(), manifest.path("taskId").asLong());
        assertEquals(BASE_SHA, manifest.path("baseSha").asText());
        assertEquals(BRANCH, manifest.path("branch").asText());
        JsonNode files = manifest.path("files");
        assertEquals(2, files.size(), "两个文件都要在 manifest 里");

        for (JsonNode file : files) {
            String path = file.path("path").asText();
            String sha = file.path("sha256").asText();
            byte[] packed = zip.get("files/" + path);
            assertEquals(sha, sha256Hex(packed),
                    "manifest 与包内内容不一致（" + path + "）：那 P3 会一直判不一致，而人是照包里的内容提交的");
        }
    }

    // ---------- 判据③：新增文件从 /dev/null 起 ----------

    @Test
    @DisplayName("③ 基线里没有的文件 → diff 从 --- /dev/null 起（不许当成修改）")
    void newFileDiffStartsFromDevNull() throws IOException {
        Fixture f = fixture("newfile");

        Map<String, byte[]> zip = unzip(patchBundleService.export(f.taskId(), 7L, "张开发").zip());
        String patch = new String(zip.get("patches/" + PATH_NEW + ".patch"), StandardCharsets.UTF_8);

        assertTrue(patch.contains("--- /dev/null"), "新增文件必须从 /dev/null 起：\n" + patch);
        assertTrue(patch.contains("+++ b/" + PATH_NEW), patch);
        assertTrue(patch.contains("+package com.bank.gen;"), "新增内容得真的在里面");
        assertTrue(patch.contains("new file mode"), "带上 new file mode，git 才知道这是新建");

        // 已有文件则相反：必须按 a/<path> 走，不能被当成新增
        String modifiedPatch = new String(zip.get("patches/" + PATH_MODIFIED + ".patch"), StandardCharsets.UTF_8);
        assertTrue(modifiedPatch.contains("--- a/" + PATH_MODIFIED),
                "已有文件被当成新增的话，git apply 会整份覆盖原文件且不报冲突：\n" + modifiedPatch);
        assertTrue(modifiedPatch.contains("-package com.bank.gen;"), "修改 patch 要把旧内容删掉");
    }

    // ---------- 判据④：真 git 跑一遍 ----------

    @Test
    @DisplayName("④ 修改文件的补丁能从基线 apply 成功，apply 后内容与 files/ 逐字节一致")
    void patchesApplyCleanlyWithRealGit() throws Exception {
        Fixture f = fixture("gitapply");

        Map<String, byte[]> zip = unzip(patchBundleService.export(f.taskId(), 7L, "张开发").zip());
        Path work = Files.createTempDirectory("bundle-apply-");
        try {
            assertGitAvailable();
            run(work, "git", "init", "-q");
            // 关掉 EOL 转换：本机 git 的 core.autocrlf 可能是 true（Windows 默认），
            // 那会把 LF 的补丁写成 CRLF 文件，于是"内容一致"这条断言测得其实是 git 的 EOL 策略，
            // 而不是我们生成的补丁对不对。这里钉死 LF，才是真的在验 diff。
            run(work, "git", "config", "core.autocrlf", "false");
            run(work, "git", "config", "core.safecrlf", "false");
            // 基线：只有那个「已有文件」，且末尾没有换行
            Path modified = work.resolve(PATH_MODIFIED);
            Files.createDirectories(modified.getParent());
            Files.writeString(modified, BASE_CONTENT, StandardCharsets.UTF_8);

            // 干跑：能不能打上（行尾、无尾换行不对的话这里就会失败）
            run(work, "git", "apply", "--check",
                    writePatch(work, PATH_MODIFIED, zip).toString(), writePatch(work, PATH_NEW, zip).toString());

            // 真打：打完之后必须与包里的完整内容逐字节一致
            run(work, "git", "apply",
                    writePatch(work, PATH_MODIFIED, zip).toString(), writePatch(work, PATH_NEW, zip).toString());
            assertEquals(new String(zip.get("files/" + PATH_MODIFIED), StandardCharsets.UTF_8),
                    Files.readString(modified, StandardCharsets.UTF_8),
                    "apply 后的内容必须与 files/ 里那份逐字节一致（含末尾换行）");
            assertEquals(new String(zip.get("files/" + PATH_NEW), StandardCharsets.UTF_8),
                    Files.readString(work.resolve(PATH_NEW), StandardCharsets.UTF_8),
                    "新增文件同理");
        } finally {
            deleteRecursively(work);
        }
    }

    // ---------- 附：审计与"没有素材" ----------

    @Test
    @DisplayName("导出一条审计 PATCH_BUNDLE_EXPORT（任务 id、文件数、补丁数）")
    void exportIsAudited() {
        Fixture f = fixture("audit");
        long before = auditLogRepository.countByRequirementId(f.requirementId());

        patchBundleService.export(f.taskId(), 7L, "张开发");

        assertEquals(before + 1, auditLogRepository.countByRequirementId(f.requirementId()),
                "导出是显式动作，必须留痕");
    }

    // ---------- 判据⑤：零字节新文件（P6-4） ----------

    @Test
    @DisplayName("⑤ 零字节新文件不出 hunk，且真 git 能打上并建出 0 字节文件")
    void emptyNewFilePatchAppliesWithRealGit() throws Exception {
        assertGitAvailable();
        Fixture f = fixture("empty");
        String path = "src/main/java/com/bank/gen/Empty.java";
        fileStore.saveForTask(f.taskId(), List.of(
                new PlatformGenCoordinator.GenArtifact(path, "Empty", "", false, "CREATE")));
        doReturn(null).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(path), any());

        Map<String, byte[]> zip = unzip(patchBundleService.export(f.taskId(), 7L, "张开发").zip());
        String patch = new String(zip.get("patches/" + path + ".patch"), StandardCharsets.UTF_8);
        assertFalse(patch.contains("@@"),
                "零字节新文件不许出 hunk：`@@ -0,0 +0,0 @@` 后面零行内容，git 判 corrupt patch：\n" + patch);

        Path work = Files.createTempDirectory("bundle-empty");
        run(work, "git", "init", "-q");
        run(work, "git", "config", "core.autocrlf", "false");
        run(work, "git", "apply", writePatch(work, path, zip).toAbsolutePath().toString());

        Path created = work.resolve(path);
        assertTrue(Files.exists(created), "git apply 返回 0 却没建出文件");
        assertEquals(0, Files.size(created), "应该是 0 字节文件");
    }

    // ---------- 判据⑥：`..` 只在成段时才拒（P6-6） ----------

    @Test
    @DisplayName("⑥ 段内含 `..` 子串（a..b/X.java）是合法路径，不许整包 409；真正的穿越照旧拒")
    void pathWithDoubleDotInsideSegmentIsNotRejected() throws IOException {
        Fixture f = fixture("dots");
        String legal = "docs/v1..2/readme.md";
        fileStore.saveForTask(f.taskId(), List.of(
                new PlatformGenCoordinator.GenArtifact(legal, "Doc", "hello\n", false, "CREATE")));
        doReturn(null).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(legal), any());

        Map<String, byte[]> zip = unzip(patchBundleService.export(f.taskId(), 7L, "张开发").zip());
        assertTrue(zip.containsKey("patches/" + legal + ".patch"),
                "`docs/v1..2/readme.md` 是合法文件名，被子串判成穿越就是在冤枉正常路径：" + zip.keySet());

        // 反向：真正的穿越必须照旧拒绝（别把守卫一起放掉了）
        fileStore.saveForTask(f.taskId(), List.of(
                new PlatformGenCoordinator.GenArtifact("../evil.txt", "Evil", "x\n", false, "CREATE")));
        assertThrows(com.bank.aird.common.BusinessException.class,
                () -> patchBundleService.export(f.taskId(), 7L, "张开发"),
                "段等于 `..` 才是穿越，必须拒");
    }

    // ---------- 判据⑦：基线三态（P8-2 / P8-5） ----------

    @Test
    @DisplayName("⑦ 删除项 + 基线里确实没有它 → 导出照常，manifest 保留 diffKind=absent（不静默丢一项）")
    void deleteRowWithAbsentBaselineKeepsManifestEntry() throws IOException {
        Fixture f = fixture("absent");
        String gone = "src/main/java/com/bank/gen/Gone.java";
        fileStore.saveForTask(f.taskId(), List.of(
                new PlatformGenCoordinator.GenArtifact(PATH_NEW, "TransferController", NEW_FILE_CONTENT, false, "CREATE"),
                new PlatformGenCoordinator.GenArtifact(gone, "Gone", null, false, "DELETE")));
        doReturn(null).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(gone), any());

        Map<String, byte[]> zip = unzip(patchBundleService.export(f.taskId(), 7L, "张开发").zip());

        JsonNode manifest = new ObjectMapper().readTree(zip.get("manifest.json"));
        JsonNode absent = null;
        for (JsonNode file : manifest.path("files")) {
            if (gone.equals(file.path("path").asText())) {
                absent = file;
            }
        }
        assertNotNull(absent, "删除项必须在 manifest 里留一项——导出包少一项，人就少知道一件事");
        assertEquals("absent", absent.path("diffKind").asText(),
                "基线里没有这个文件 → diffKind=absent（不是 delete、也不是 new）");
        assertEquals("delete", absent.path("changeHint").asText(),
                "changeHint 仍记模型声明的 delete：回查侧就是按它判「不存在即 matched」，改词会让判据失配");
        assertFalse(zip.containsKey("patches/" + gone + ".patch"), "absent 项不生成补丁（基线里没有可删的内容）");
        // 包内 README 必须交代这一项，否则人翻包时看不到它，会以为平台漏了；
        // 更糟的是他会照着「做法二」去找一个不存在的文件删——那正是定 absent 这个值时要避免的动作。
        String readme = new String(zip.get("README.md"), StandardCharsets.UTF_8);
        assertTrue(readme.contains("absent"), "必须点明 absent 这个词，否则人不知道这一档是什么：" + readme);
        assertTrue(readme.contains("无需处理"), readme);
        assertTrue(readme.contains(gone), readme);
        assertTrue(readme.contains("该文件在基线中不存在，无需删除"), readme);
        // 计数必须分口径：只写「共 2 个文件」会让人以为有两个文件要处理
        assertTrue(readme.contains("共 2 项："), "计数要分类，不能只给总数：" + readme);
        assertTrue(readme.contains("1 个在基线中不存在（diffKind=absent"), readme);
        assertFalse(readme.contains("共 2 个文件。"), "总数的旧写法必须消失：" + readme);
    }

    @Test
    @DisplayName("⑦' 删除项 + 基线读不到 → 整包 502，绝不静默丢掉这一项")
    void deleteRowSurvivesUnreadableBaseline() {
        Fixture f = fixture("unreadable");
        String gone = "src/main/java/com/bank/gen/Gone.java";
        fileStore.saveForTask(f.taskId(), List.of(
                new PlatformGenCoordinator.GenArtifact(PATH_NEW, "TransferController", NEW_FILE_CONTENT, false, "CREATE"),
                new PlatformGenCoordinator.GenArtifact(gone, "Gone", null, false, "DELETE")));
        // 基线 commit 解析不出来：这时单文件的 404 无法区分"文件没有"与"整个基线读不了"
        doReturn(new GitLabApiClient.CommitInfo(false, BASE_SHA, null, null, null, null, null, null, List.of()))
                .when(gitLabSyncService).getCommit(any(), eq(BASE_SHA), any());

        BusinessException e = assertThrows(BusinessException.class,
                () -> patchBundleService.export(f.taskId(), 7L, "张开发"),
                "解析不出基线时不许「跳过删除项」了事——那等于说「没有要删的文件」");

        assertEquals(502, e.getCode(), "这是「查不了」，用 502");
        assertTrue(e.getMessage().contains("读不到基线内容"), e.getMessage());
        assertTrue(e.getMessage().contains(BASE_SHA), "要带上基线 ref，人才能去查：" + e.getMessage());
    }

    @Test
    @DisplayName("⑦'' 读不到基线的诊断不许复用「没有可导出的差异」（P8-3，修法完全不同）")
    void unreadableBaselineIsNotReportedAsNoDiff() {
        Fixture f = fixture("reason");
        fileStore.saveForTask(f.taskId(), List.of(
                new PlatformGenCoordinator.GenArtifact(PATH_NEW, "TransferController", NEW_FILE_CONTENT, false, "CREATE")));
        doThrow(new BusinessException(500, "上游 500")).when(gitLabSyncService)
                .getFileContent(anyLong(), anyString(), eq(PATH_NEW), any());

        BusinessException e = assertThrows(BusinessException.class,
                () -> patchBundleService.export(f.taskId(), 7L, "张开发"));

        assertEquals(502, e.getCode());
        String msg = e.getMessage();
        assertTrue(msg.contains("读不到基线内容"), msg);
        assertTrue(msg.contains(PATH_NEW), "要指明是读哪个文件时失败的：" + msg);
        assertTrue(msg.contains("不是「没有差异」"), "必须明说不等于没有差异：" + msg);
        assertFalse(msg.contains("无需补丁包"),
                "不能复用「没有差异/无需补丁包」——人会拿着这句话去查生成，而问题在读取：" + msg);
    }

    // ==================== 脚手架 ====================

    private record Fixture(Long taskId, Long requirementId) {
    }

    /**
     * 造一条「平台已生成、产物已落库」的任务。
     *
     * <p>基线里<b>有</b> {@code PATH_MODIFIED} 的旧内容、<b>没有</b> {@code PATH_NEW}——
     * 这正是"新增还是修改"必须靠基线判断的场景。</p>
     */
    private Fixture fixture(String tag) {
        Repo repo = repoService.create(new RepoCreateRequest("仓库" + tag, "bundle-" + tag + "-" + idGenerator.nextId(),
                "http://gitlab.intra/x/" + tag + ".git", null, "main", "职责" + tag,
                "Java17", RepoType.BACKEND, "TOKEN", null, null));
        Requirement req = new Requirement();
        req.setId(idGenerator.nextId());
        req.setCode("REQ-BUNDLE-" + tag + "-" + req.getId());
        req.setTitle("补丁包需求 " + tag);
        req.setStatus(RequirementStatus.CODE_GEN_REVIEWING);
        req.setCreatedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        requirementRepository.save(req);

        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(req.getId());
        task.setMode(CodeGenMode.PLATFORM);
        task.setStatus(CodeGenStatus.BLOCKED);
        task.setRepoId(repo.getId());
        task.setBranchName(BRANCH);
        task.setBaseRef("main");
        task.setBaseSha(BASE_SHA);
        task.setRetryRound(0);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        codeGenTaskRepository.save(task);

        fileStore.saveForTask(task.getId(), List.of(
                new PlatformGenCoordinator.GenArtifact(PATH_MODIFIED, "TransferService", NEW_CONTENT, false, "MODIFY"),
                new PlatformGenCoordinator.GenArtifact(PATH_NEW, "TransferController", NEW_FILE_CONTENT, false, "CREATE")));

        // 基线读取：只有 PATH_MODIFIED 存在
        doReturn(BASE_CONTENT).when(gitLabSyncService)
                .getFileContent(anyLong(), anyString(), eq(PATH_MODIFIED), any());
        doReturn(null).when(gitLabSyncService)
                .getFileContent(anyLong(), anyString(), eq(PATH_NEW), any());
        return new Fixture(task.getId(), req.getId());
    }

    private Path writePatch(Path work, String path, Map<String, byte[]> zip) throws IOException {
        Path target = work.resolve(path.replace('/', '_') + ".patch");
        Files.write(target, zip.get("patches/" + path + ".patch"));
        return target;
    }

    private void assertGitAvailable() throws Exception {
        Process p = new ProcessBuilder("git", "--version").redirectErrorStream(true).start();
        boolean done = p.waitFor(20, TimeUnit.SECONDS);
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        assertTrue(done && p.exitValue() == 0,
                "本用例要用真 git 验补丁能不能打上（不是「看一眼觉得对」）。当前环境取不到 git：" + out
                        + "。这不是被测代码的问题，但这条判据不能靠跳过假装通过。");
    }

    private void run(Path cwd, String... command) throws Exception {
        Process p = new ProcessBuilder(command).directory(cwd.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), "git 超时：" + String.join(" ", command));
        assertEquals(0, p.exitValue(), "git 失败（" + String.join(" ", command) + "）：\n" + out);
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try (var walk = Files.walk(path)) {
            List<Path> all = new ArrayList<>(walk.toList());
            for (int i = all.size() - 1; i >= 0; i--) {
                Files.deleteIfExists(all.get(i));
            }
        }
    }

    private static Map<String, byte[]> unzip(byte[] zip) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                out.put(entry.getName(), zis.readAllBytes());
            }
        }
        assertNotEquals(0, out.size(), "zip 是空的");
        return out;
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
