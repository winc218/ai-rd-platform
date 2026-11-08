package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.identity.CommitIdentityPreviewVO;
import com.bank.aird.dto.identity.CommitIdentitySnapshotVO;
import com.bank.aird.dto.identity.CommitMetaPreviewVO;
import com.bank.aird.dto.identity.GitIdentityConfigUpdateRequest;
import com.bank.aird.dto.identity.GitIdentityConfigVO;
import com.bank.aird.dto.identity.GitIdentityImportResultVO;
import com.bank.aird.dto.identity.GitIdentityUpdateRequest;
import com.bank.aird.dto.identity.GitIdentityVO;
import com.bank.aird.dto.identity.RepoIdentityPreviewVO;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CommitIdentitySnapshot;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CommitIdentitySnapshotRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.service.codegen.CommitMessageMetaBuilder;
import com.bank.aird.service.identity.GitIdentityResolver;
import com.bank.aird.service.identity.UserGitIdentityService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;

/**
 * 用户 Git 身份 / 提交身份预览控制器（对齐 07 §21.1、§21.2、§21.3）。
 *
 * <p>职责：用户 Git 身份维护（接口 45~48）+ 提交身份预览（接口 52）+ commit 元数据预览（接口 53）
 * + 提交身份快照（接口 54）。写操作按钮级权限校验（{@code @PreAuthorize}）。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class UserGitIdentityController extends BaseController {

    private final UserGitIdentityService userGitIdentityService;
    private final GitIdentityResolver gitIdentityResolver;
    private final ReqRepoLinkRepository reqRepoLinkRepository;
    private final RepoRepository repoRepository;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final CommitIdentitySnapshotRepository snapshotRepository;
    private final SkillExecutionLogRepository skillExecutionLogRepository;
    private final CommitMessageMetaBuilder commitMessageMetaBuilder;
    private final com.bank.aird.config.GitLabConfig gitLabConfig;

    public UserGitIdentityController(UserGitIdentityService userGitIdentityService,
                                     GitIdentityResolver gitIdentityResolver,
                                     ReqRepoLinkRepository reqRepoLinkRepository,
                                     RepoRepository repoRepository,
                                     CodeGenTaskRepository codeGenTaskRepository,
                                     CommitIdentitySnapshotRepository snapshotRepository,
                                     SkillExecutionLogRepository skillExecutionLogRepository,
                                     CommitMessageMetaBuilder commitMessageMetaBuilder,
                                     com.bank.aird.config.GitLabConfig gitLabConfig) {
        this.userGitIdentityService = userGitIdentityService;
        this.gitIdentityResolver = gitIdentityResolver;
        this.reqRepoLinkRepository = reqRepoLinkRepository;
        this.repoRepository = repoRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.snapshotRepository = snapshotRepository;
        this.skillExecutionLogRepository = skillExecutionLogRepository;
        this.commitMessageMetaBuilder = commitMessageMetaBuilder;
        this.gitLabConfig = gitLabConfig;
    }

    // ---------- 接口 45~48：用户 Git 身份（系统管理） ----------

    /** 45. 读取用户 Git 身份。 */
    @GetMapping("/users/{id}/git-identity")
    @PreAuthorize("hasAuthority('user:git-identity')")
    public ApiResponse<GitIdentityVO> getGitIdentity(@PathVariable Long id) {
        return ApiResponse.ok(userGitIdentityService.get(id));
    }

    /** 46. 更新用户 Git 身份（实时域校验，非法域 400；变更留痕）。 */
    @PutMapping("/users/{id}/git-identity")
    @PreAuthorize("hasAuthority('user:git-identity')")
    public ApiResponse<GitIdentityVO> updateGitIdentity(@PathVariable Long id,
                                                        @RequestBody GitIdentityUpdateRequest request) {
        return ApiResponse.ok(userGitIdentityService.update(id, request, currentUserId()));
    }

    /** 47. 批量导入 Git 身份（CSV / XLSX，逐行域校验）。 */
    @PostMapping("/users/git-identity/import")
    @PreAuthorize("hasAuthority('user:git-identity')")
    public ApiResponse<GitIdentityImportResultVO> importGitIdentity(@RequestParam("file") MultipartFile file) {
        return ApiResponse.ok(userGitIdentityService.importFile(file, currentUserId()));
    }

    /** 48. 读取邮箱域白/黑名单配置。 */
    @GetMapping("/system/git-identity-config")
    @PreAuthorize("hasAuthority('system:config')")
    public ApiResponse<GitIdentityConfigVO> getGitIdentityConfig() {
        return ApiResponse.ok(userGitIdentityService.getConfig());
    }

    /** 48. 更新邮箱域白/黑名单配置。 */
    @PutMapping("/system/git-identity-config")
    @PreAuthorize("hasAuthority('system:config')")
    public ApiResponse<GitIdentityConfigVO> updateGitIdentityConfig(
            @RequestBody GitIdentityConfigUpdateRequest request) {
        return ApiResponse.ok(userGitIdentityService.updateConfig(request));
    }

    // ---------- 接口 52：提交身份预览 ----------

    /** 52. 需求级提交身份预览（逐仓库 author/committer/域名 + 解析来源 + 阻断提示）。 */
    @GetMapping("/requirements/{id}/commit-identity/preview")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<CommitIdentityPreviewVO> previewCommitIdentity(@PathVariable Long id) {
        List<RepoIdentityPreviewVO> repos = new ArrayList<>();
        for (ReqRepoLink link : reqRepoLinkRepository.findByRequirementId(id)) {
            repos.add(previewOne(link.getRepoId(), id));
        }
        return ApiResponse.ok(new CommitIdentityPreviewVO(id, repos, gitLabConfig.isMock()));
    }

    private RepoIdentityPreviewVO previewOne(Long repoId, Long requirementId) {
        Repo repo = repoRepository.findById(repoId).orElse(null);
        GitIdentityResolver.IdentityPreview preview = gitIdentityResolver.preview(repoId, requirementId);
        return RepoIdentityPreviewVO.of(preview,
                repo == null ? null : repo.getRepoKey(), repo == null ? null : repo.getName());
    }

    // ---------- 接口 53：commit 元数据预览 ----------

    /** 53. 将写入的 commit message Trailer 段预览（§17）。 */
    @GetMapping("/code-gen/tasks/{id}/commit-meta/preview")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<CommitMetaPreviewVO> previewCommitMeta(@PathVariable Long id) {
        CodeGenTask task = codeGenTaskRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("代码生成任务不存在: " + id));
        GitIdentityResolver.IdentityPreview preview =
                gitIdentityResolver.preview(task.getRepoId(), task.getRequirementId());

        CommitMessageMetaBuilder.SkillMeta skill = latestSkillMeta(task.getRequirementId());
        CommitMessageMetaBuilder.CommitIdentity identity = new CommitMessageMetaBuilder.CommitIdentity(
                preview.authorName(), preview.authorEmail(), null, null);

        String requirementCode = "REQ-" + task.getRequirementId();
        List<String> trailers = commitMessageMetaBuilder.trailers(requirementCode, task.getMode(), skill, identity);
        String message = commitMessageMetaBuilder.build("（提交身份预览）", requirementCode, task.getMode(),
                skill, identity, null);
        String mode = task.getMode() == null ? CodeGenMode.PLATFORM.name() : task.getMode().name();
        return ApiResponse.ok(new CommitMetaPreviewVO(id, requirementCode, mode, trailers, message));
    }

    private CommitMessageMetaBuilder.SkillMeta latestSkillMeta(Long requirementId) {
        SkillExecutionLog last = null;
        for (SkillExecutionLog log : skillExecutionLogRepository.findByRequirementIdOrderByIdAsc(requirementId)) {
            last = log;
        }
        if (last == null) {
            return new CommitMessageMetaBuilder.SkillMeta("code_generate", null, null);
        }
        return new CommitMessageMetaBuilder.SkillMeta("code_generate",
                last.getSkillVersionId() == null ? null : String.valueOf(last.getSkillVersionId()),
                last.getModelName());
    }

    // ---------- 接口 54：提交身份快照 ----------

    /** 54. 提交身份快照（CommitIdentitySnapshot）。 */
    @GetMapping("/code-gen/tasks/{id}/identity-snapshot")
    public ApiResponse<CommitIdentitySnapshotVO> getIdentitySnapshot(@PathVariable Long id) {
        CommitIdentitySnapshot snapshot = snapshotRepository
                .findFirstByCodeGenTaskIdOrderByIdDesc(id).orElse(null);
        if (snapshot == null) {
            return ApiResponse.ok(null);
        }
        return ApiResponse.ok(CommitIdentitySnapshotVO.of(snapshot));
    }
}
