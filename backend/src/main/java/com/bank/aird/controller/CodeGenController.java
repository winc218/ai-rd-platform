package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.codegen.CodeGenArtifactsRejectedVO;
import com.bank.aird.dto.codegen.CodeGenOutboxVO;
import com.bank.aird.dto.codegen.CodeGenTaskRequest;
import com.bank.aird.dto.codegen.CodeGenTaskVO;
import com.bank.aird.dto.codegen.CommitVerifyVO;
import com.bank.aird.dto.codegen.ConfirmLocalRequest;
import com.bank.aird.dto.codegen.RegisterBranchRequest;
import com.bank.aird.dto.codegen.TerminateRequest;
import com.bank.aird.dto.codegen.VerifyRecordVO;
import com.bank.aird.dto.gitlab.BranchVerifyVO;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodegenPublishOutbox;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.User;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.codegen.ArtifactRejectionService;
import com.bank.aird.service.codegen.CodeGenModeResolver;
import com.bank.aird.service.codegen.CodeGenRetryability;
import com.bank.aird.service.codegen.LocalAgentGenCoordinator;
import com.bank.aird.service.codegen.PatchBundleService;
import com.bank.aird.service.codegen.PlatformGenCoordinator;
import com.bank.aird.service.codegen.PublishOutboxService;
import com.bank.aird.service.codegen.PublishRecoveryJob;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 代码生成双模式控制器（对齐 07 §9.5 接口 31~39）。
 */
@RestController
@RequestMapping("/api/v1")
public class CodeGenController extends BaseController {

    private final PlatformGenCoordinator platformGenCoordinator;
    private final LocalAgentGenCoordinator localAgentGenCoordinator;
    private final CodeGenModeResolver modeResolver;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final RepoRepository repoRepository;
    private final PublishRecoveryJob publishRecoveryJob;
    private final ArtifactRejectionService artifactRejectionService;
    /** 详情/重试/列表共用的一处「重试可不可行」判据来源（{@code codegen_publish_outbox.state}）。 */
    private final PublishOutboxService publishOutboxService;
    /** 路径C 形态1：导出补丁包（平台生成、人在本地提交）。 */
    private final PatchBundleService patchBundleService;

    public CodeGenController(PlatformGenCoordinator platformGenCoordinator,
                             LocalAgentGenCoordinator localAgentGenCoordinator,
                             CodeGenModeResolver modeResolver,
                             CodeGenTaskRepository codeGenTaskRepository,
                             RepoRepository repoRepository,
                             PublishRecoveryJob publishRecoveryJob,
                             ArtifactRejectionService artifactRejectionService,
                             PublishOutboxService publishOutboxService,
                             PatchBundleService patchBundleService) {
        this.platformGenCoordinator = platformGenCoordinator;
        this.localAgentGenCoordinator = localAgentGenCoordinator;
        this.modeResolver = modeResolver;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.repoRepository = repoRepository;
        this.publishRecoveryJob = publishRecoveryJob;
        this.artifactRejectionService = artifactRejectionService;
        this.publishOutboxService = publishOutboxService;
        this.patchBundleService = patchBundleService;
    }

    /** 31. 创建任务（模式A 全链路 / 模式B 阻断登记）。 */
    @PostMapping("/code-gen/tasks")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<List<CodeGenTaskVO>> create(@RequestBody CodeGenTaskRequest request) {
        User user = currentUser();
        CodeGenMode mode = modeResolver.resolve(request.mode());
        boolean forceStageGate = Boolean.TRUE.equals(request.forceStageGate());
        List<CodeGenTask> tasks = (mode == CodeGenMode.LOCAL)
                ? localAgentGenCoordinator.start(request.requirementId(), request.repoIds(),
                user.getId(), user.getName(), forceStageGate)
                : platformGenCoordinator.run(request.requirementId(), request.repoIds(),
                user.getId(), user.getName(), forceStageGate);
        return ApiResponse.ok(tasks.stream().map(this::toVO).toList());
    }

    /** 32. 任务详情。 */
    @GetMapping("/code-gen/tasks/{id}")
    public ApiResponse<CodeGenTaskVO> detail(@PathVariable Long id) {
        return ApiResponse.ok(toVO(localAgentGenCoordinator.getOrThrow(id)));
    }

    /** 33. 需求下全部代码生成任务（按仓库）。 */
    @GetMapping("/requirements/{id}/code-gen/tasks")
    public ApiResponse<List<CodeGenTaskVO>> tasksOfRequirement(@PathVariable Long id) {
        return ApiResponse.ok(codeGenTaskRepository.findByRequirementId(id).stream()
                .map(this::toVO).toList());
    }

    /** 34. 模式B 登记分支（→ WAIT_MANUAL_CONFIRM）。 */
    @PostMapping("/code-gen/tasks/{id}/register-branch")
    @PreAuthorize("hasAuthority('codegen:register-branch')")
    public ApiResponse<CodeGenTaskVO> registerBranch(@PathVariable Long id,
                                                     @RequestBody RegisterBranchRequest request) {
        User user = currentUser();
        CodeGenTask task = localAgentGenCoordinator.registerBranch(id,
                request == null ? null : request.branchName(), user.getId(), user.getName());
        return ApiResponse.ok(toVO(task));
    }

    /** 35. 模式B 手动确认（入参 {@code {branchName}} 校验后 → VERIFYING，触发回查；仅声明，不作放行依据）。 */
    @PostMapping("/code-gen/tasks/{id}/confirm-local")
    @PreAuthorize("hasAuthority('codegen:register-branch')")
    public ApiResponse<CodeGenTaskVO> confirmLocal(@PathVariable Long id,
                                                   @RequestBody(required = false) ConfirmLocalRequest request) {
        User user = currentUser();
        CodeGenTask task = localAgentGenCoordinator.confirmLocal(id,
                request == null ? null : request.branchName(), user.getId(), user.getName());
        return ApiResponse.ok(toVO(task));
    }

    /** 36. 手动触发 GitLab 回查。 */
    @PostMapping("/code-gen/tasks/{id}/verify")
    @PreAuthorize("hasAuthority('codegen:verify-branch')")
    public ApiResponse<BranchVerifyVO> verify(@PathVariable Long id) {
        User user = currentUser();
        GitLabSyncService.VerifyResult result =
                localAgentGenCoordinator.verify(id, user.getId(), user.getName());
        return ApiResponse.ok(BranchVerifyVO.of(result));
    }

    /**
     * 36b. 核对提交（孤儿提交的人工出口）。
     *
     * <p>{@code «提交结果未知»} 的行不能靠「点一下按钮改成通过」——这里走的仍是那条回查逻辑：
     * 取分支当前内容、逐文件比哈希，<b>比对结论与定时恢复完全同一套</b>。无论结论是认领、
     * 不符还是未落地，都落一条审计（含回查到的 sha），事后能回答「凭什么改成已推送」。</p>
     */
    @PostMapping("/code-gen/tasks/{id}/verify-commit")
    @PreAuthorize("hasAuthority('codegen:verify-branch')")
    public ApiResponse<CommitVerifyVO> verifyCommit(@PathVariable Long id) {
        User user = currentUser();
        // 走 verifyAndReport 而不是 verifyAndClaim：回执里要带 verifiedNow。
        // 成功路径上这是短路回执（outbox 已被认领），届时 verifiedNow=false ——
        // 看响应就知道「这次没查」，不必去翻审计表才发现。
        return ApiResponse.ok(publishRecoveryJob.verifyAndReport(id, user.getId(), user.getName()));
    }

    /**
     * 36c. 发布记录只读比对（{@code 平台当初打算提交哪些文件} vs {@code 分支此刻的真实内容}）。
     *
     * <p><b>这是一次查询，不是一次判定</b>：不改任何状态、不写审计、不发提交。
     * 内容对不上时如实返回 {@code MISMATCH}，但那不表示任务失败——⑤ 成功之后开发人员
     * 本就会继续往这条分支 push，那时不一致是正常的。要推进状态请用
     * {@code verify-commit}，那一条才是有副作用、有留痕的判定。</p>
     *
     * <p>权限点与 {@code verify-commit} 相同（{@code codegen:verify-branch}）：
     * 能看到别人分支内容的人，本来就是那几个能核对提交的人。</p>
     */
    @GetMapping("/code-gen/tasks/{id}/outbox")
    @PreAuthorize("hasAuthority('codegen:verify-branch')")
    public ApiResponse<CodeGenOutboxVO> outbox(@PathVariable Long id) {
        return ApiResponse.ok(publishRecoveryJob.inspect(id));
    }

    /**
     * 36d. 被拒文件明细（{@code 闸门打回了哪几个文件、为什么}）。
     *
     * <p><b>为什么要有这个端点</b>：闸门阻断时任务上只有一句
     * 「模型产出 N 个文件，其中 M 个无法安全提交」。这句话说清了「出事了」，
     * 但说不出「是哪几个」。而这两种情况的处置完全不同——模型产出了
     * {@code unknown-0} 这种垃圾路径要让它重试；两个故事各自写了同一个公共类
     * 却内容不同，那是平台「逐故事独立生成」的结构问题，要修合并规则而不是放宽闸门。
     * 没有明细，这两者在页面上长得一模一样。</p>
     *
     * <p><b>这是一次查询，不是一次判定</b>：不改任何状态、不写审计、不动
     * {@code updated_at}，与 outbox 那条同一条规矩。同理，权限点也用
     * {@code codegen:verify-branch}——能核对提交内容的人，才需要看被拒内容。</p>
     *
     * <p><b>{@code recorded=false} 时不要读成「没有文件被拒」</b>：明细这一列是后加的，
     * 历史上失败的任务确实没记。那种情况下 {@code totalFiles} 返回 {@code null}，
     * 一个数都不编——把「不知道」说成「没有」比不给数据更糟。</p>
     */
    @GetMapping("/code-gen/tasks/{id}/artifacts-rejected")
    @PreAuthorize("hasAuthority('codegen:verify-branch')")
    public ApiResponse<CodeGenArtifactsRejectedVO> artifactsRejected(@PathVariable Long id) {
        return ApiResponse.ok(artifactRejectionService.inspect(id));
    }

    /** 37. 回查记录。 */
    @GetMapping("/code-gen/tasks/{id}/verify-records")
    public ApiResponse<List<VerifyRecordVO>> verifyRecords(@PathVariable Long id) {
        return ApiResponse.ok(localAgentGenCoordinator.verifyRecords(id).stream()
                .map(VerifyRecordVO::of).toList());
    }

    /** 38. 终止任务。 */
    @PostMapping("/code-gen/tasks/{id}/terminate")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<CodeGenTaskVO> terminate(@PathVariable Long id,
                                                @RequestBody(required = false) TerminateRequest request) {
        User user = currentUser();
        CodeGenTask task = localAgentGenCoordinator.terminate(id,
                request == null ? null : request.reason(), user.getId(), user.getName());
        return ApiResponse.ok(toVO(task));
    }

    /** 39. 重试（模式A 重置轮次 / 模式B 重回登记）。 */
    @PostMapping("/code-gen/tasks/{id}/retry")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<CodeGenTaskVO> retry(@PathVariable Long id) {
        User user = currentUser();
        CodeGenTask task = localAgentGenCoordinator.retry(id, user.getId(), user.getName());
        return ApiResponse.ok(toVO(task));
    }

    /**
     * 40. 导出补丁包（路径C 形态1：平台生成、人在本地提交）。
     *
     * <p><b>为什么需要它</b>：路径C 下平台<b>不 push</b>（身份/凭据 fail-closed，这是设计不是缺陷），
     * 于是任务停在失败终态（{@code FAILED}，见 {@code PlatformGenCoordinator.markTaskFailed}——
     * <b>失败的是"平台代你 push"这一步，生成本身成功、产物已落库</b>），
     * 而产物原本只在内存里活一下——人拿不到任何东西，"在本地提交"无从谈起。
     * 这个端点把已落库的产物（V42）打成 zip，带上补丁、完整内容与"你该敲什么"的说明。</p>
     *
     * <p><b>权限：给的是源码全文，参照物不是任务详情</b>（详情只有元数据），而是同类的
     * {@code /outbox}（也返回分支真实内容，带 {@code codegen:verify-branch}）。能发起生成的人必须
     * 能把自己那次生成拿走（路径C 的牵头人就在这一类），能核对提交的人也要能看。</p>
     *
     * <p><b>实际持有这两个权限点的角色</b>（<b>按 {@code role_menu} 实际数据核对，2026-11-24</b>）：
     * {@code PLATFORM_ADMIN} 两个都有、{@code DEVELOPER} 两个都有、{@code REQ_MANAGER} 只有
     * {@code codegen:run}、{@code QA} 与 {@code BUSINESS_OWNER} 都没有。
     * 授予链在 {@code V11__repo_codegen_increment.sql}：菜单 89/91 插在同一文件，紧接着
     * {@code INSERT INTO role_menu SELECT 6000+id, 1, id FROM menu WHERE id BETWEEN 80 AND 97;}
     * 把 80~97 整段授给平台管理员（<b>先插入、后授予</b>，所以管理员拿得到）。
     * 查库语句：{@code SELECT role_id, COUNT(*) FROM role_menu WHERE menu_id IN (89,91) GROUP BY role_id;}
     * → {@code 1:2, 2:1, 3:2}。</p>
     */
    @PreAuthorize("hasAnyAuthority('codegen:run','codegen:verify-branch')")
    @PostMapping("/code-gen/tasks/{id}/patch-bundle")
    public ResponseEntity<byte[]> patchBundle(@PathVariable Long id) {
        User user = currentUser();
        PatchBundleService.Bundle bundle = patchBundleService.export(id, user.getId(), user.getName());
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + bundle.fileName())
                .contentType(MediaType.parseMediaType("application/zip"))
                .body(bundle.zip());
    }

    private CodeGenTaskVO toVO(CodeGenTask task) {
        String repoName = task.getRepoId() == null ? null
                : repoRepository.findById(task.getRepoId()).map(Repo::getName).orElse(null);
        // 这里必须真的去查 outbox，否则 retryableState 恒 null，前端 CodegenCommitStatusCard.tsx:51
        // 读的 task.retryable 依旧 undefined——字段加在 VO 上却没人填，就是「值算得出来但没接上线」
        // 的第四种形态。查过但没有记录 → UNKNOWN；这与「没查」的 null 是两件事，见 CodeGenTaskVO。
        String retryableState = CodeGenRetryability.stateOf(publishOutboxService.findByTaskId(task.getId())
                .map(CodegenPublishOutbox::getState).orElse(null));
        // 有没有可导出的产物，必须在响应里说清楚：路径C 的任务停在 FAILED（身份阻断）；
        // 注意 FAILED 也可能是"生成失败"，所以状态回答不了这个问题，只能去查产物表。
        // 而 BLOCKED 同时是模式B 的阻断态。前端按状态猜就会画出「点了一定 409」的按钮，
        // 或者在真正该显示的渲染分支里根本没有它。判据只能是"库里到底有没有"。
        return CodeGenTaskVO.of(task, repoName, retryableState,
                patchBundleService.hasArtifacts(task.getId()));
    }
}
