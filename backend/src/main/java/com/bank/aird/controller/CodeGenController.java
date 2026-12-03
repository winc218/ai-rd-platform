package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.codegen.ChangePlanConfirmRequest;
import com.bank.aird.dto.codegen.ChangePlanVO;
import com.bank.aird.dto.codegen.CodeGenArtifactsRejectedVO;
import com.bank.aird.dto.codegen.CodeGenFileVO;
import com.bank.aird.dto.codegen.CodeGenOutboxVO;
import com.bank.aird.dto.codegen.CodeGenTaskRequest;
import com.bank.aird.dto.codegen.CodeGenTaskVO;
import com.bank.aird.dto.codegen.CommitVerifyVO;
import com.bank.aird.dto.codegen.ConfirmLocalRequest;
import com.bank.aird.dto.codegen.FileRetryRequest;
import com.bank.aird.dto.codegen.FileRetryVO;
import com.bank.aird.dto.codegen.MrReviewNotePageVO;
import com.bank.aird.dto.codegen.MrReviewNoteSyncVO;
import com.bank.aird.dto.codegen.RegisterBranchRequest;
import com.bank.aird.dto.codegen.TerminateRequest;
import com.bank.aird.dto.codegen.VerifyRecordVO;
import com.bank.aird.dto.gitlab.BranchVerifyVO;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.CodegenPublishOutbox;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.User;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.MrReviewNoteService;
import com.bank.aird.service.RbacService;
import com.bank.aird.service.codegen.ArtifactRejectionService;
import com.bank.aird.service.codegen.CodeGenModeResolver;
import com.bank.aird.service.codegen.CodeGenRetryability;
import com.bank.aird.service.codegen.ChangePlanService;
import com.bank.aird.service.codegen.FileLevelRetryService;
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
import org.springframework.web.bind.annotation.RequestParam;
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
    /** P0-2 按文件重做：产物清单 + 按路径就地合并。 */
    private final FileLevelRetryService fileLevelRetryService;
    /** P0-1 改动计划：读 / 确认 / 放弃。 */
    private final ChangePlanService changePlanService;
    /** P0-3 MR 评审意见：读列表 / 手工同步一次（只读镜像，不写 GitLab、不改任务状态）。 */
    private final MrReviewNoteService mrReviewNoteService;
    /** V52 产物按人隔离：判断"能否看全部"（权限点 codegen:view-all）。 */
    private final RbacService rbacService;

    public CodeGenController(PlatformGenCoordinator platformGenCoordinator,
                             LocalAgentGenCoordinator localAgentGenCoordinator,
                             CodeGenModeResolver modeResolver,
                             CodeGenTaskRepository codeGenTaskRepository,
                             RepoRepository repoRepository,
                             PublishRecoveryJob publishRecoveryJob,
                             ArtifactRejectionService artifactRejectionService,
                             PublishOutboxService publishOutboxService,
                             PatchBundleService patchBundleService,
                             FileLevelRetryService fileLevelRetryService,
                             ChangePlanService changePlanService,
                             MrReviewNoteService mrReviewNoteService,
                             RbacService rbacService) {
        this.platformGenCoordinator = platformGenCoordinator;
        this.localAgentGenCoordinator = localAgentGenCoordinator;
        this.modeResolver = modeResolver;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.repoRepository = repoRepository;
        this.publishRecoveryJob = publishRecoveryJob;
        this.artifactRejectionService = artifactRejectionService;
        this.publishOutboxService = publishOutboxService;
        this.patchBundleService = patchBundleService;
        this.fileLevelRetryService = fileLevelRetryService;
        this.changePlanService = changePlanService;
        this.mrReviewNoteService = mrReviewNoteService;
        this.rbacService = rbacService;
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

    /**
     * 32. 任务详情。
     *
     * <p>V52：详情暴露的是"谁生成的、改了哪些文件、产物路径"，对别人就是可复用的情报，
     * 所以与导出口径一致——非本人且无 {@code codegen:view-all} 一律 403。</p>
     */
    @GetMapping("/code-gen/tasks/{id}")
    public ApiResponse<CodeGenTaskVO> detail(@PathVariable Long id) {
        CodeGenTask task = localAgentGenCoordinator.getOrThrow(id);
        assertTaskAccessible(task, currentUser());
        return ApiResponse.ok(toVO(task));
    }

    /**
     * 33. 需求下的代码生成任务。
     *
     * <p><b>V52 起默认只看自己的</b>：同需求同仓库可以有多个人的产物，列表若不过滤，
     * 甲会看到乙的任务并以为是自己的——上一轮的并发担心正是这么来的。</p>
     *
     * <p><b>为什么要有 {@code scope} 这个显式参数，而不是"管理员自动看全部"</b>：
     * 悄悄放开等于没隔离。要看得多说 {@code scope=all}，并且必须有
     * {@code codegen:view-all}——这样"谁看了全部"在权限管理页里查得到。</p>
     */
    @GetMapping("/requirements/{id}/code-gen/tasks")
    public ApiResponse<List<CodeGenTaskVO>> tasksOfRequirement(
            @PathVariable Long id,
            @RequestParam(required = false, defaultValue = "mine") String scope) {
        User user = currentUser();
        List<CodeGenTask> tasks = codeGenTaskRepository.findByRequirementId(id);
        if ("all".equalsIgnoreCase(scope)) {
            if (!rbacService.hasPermission(user.getId(), "codegen:view-all")) {
                throw new BusinessException(403, "查看全部代码产物需要权限 codegen:view-all（仅平台管理员）；"
                        + "默认只显示你自己发起的产物");
            }
        } else {
            tasks = tasks.stream().filter(t -> isTaskVisibleTo(t, user.getId())).toList();
        }
        return ApiResponse.ok(tasks.stream().map(this::toVO).toList());
    }

    /**
     * 产物是否对这个人可见。
     *
     * <p>{@code ownerId == null} 时放行：那是 V52 之前的历史任务（回填也补不上的极少数）。
     * 对它们"藏起来"比"放出来"更糟——藏起来等于凭空少了一批产物，而没有任何地方能解释它去哪了。</p>
     */
    private boolean isTaskVisibleTo(CodeGenTask task, Long userId) {
        return task.getOwnerId() == null || task.getOwnerId().equals(userId);
    }

    /**
     * 动作层归属校验（V52）。
     *
     * <p><b>为什么列表过滤之外还要在每个动作上判一次</b>：列表只管"看不看得到列表"，
     * 拿到 taskId 照样能调导出接口。而补丁包里是<b>完整源码</b>，这不叫"多看一眼"，
     * 叫"能拿走"。所以凡是要内容的地方都必须自己判一次归属。</p>
     */
    private void assertTaskAccessible(CodeGenTask task, User user) {
        if (isTaskVisibleTo(task, user.getId())) {
            return;
        }
        if (rbacService.hasPermission(user.getId(), "codegen:view-all")) {
            return;
        }
        String who = task.getOwnerName() == null ? "其他成员" : task.getOwnerName();
        throw new BusinessException(403, "这是 " + who + " 发起的代码生成产物，你看不到也导不出。"
                + "如需查看全部产物，请联系管理员授予 codegen:view-all");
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
        // V52：补丁包里是完整源码，导出前必须判归属。只在列表过滤是不够的——
        // 知道 taskId 就能直接调这个接口，那不叫"看见"，叫"拿走"。
        CodeGenTask task = codeGenTaskRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("代码生成任务不存在: " + id));
        assertTaskAccessible(task, user);
        PatchBundleService.Bundle bundle = patchBundleService.export(id, user.getId(), user.getName());
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + bundle.fileName())
                .contentType(MediaType.parseMediaType("application/zip"))
                .body(bundle.zip());
    }

    /**
     * 40a. 该任务的已落库产物清单（<b>P0-2：按文件重做的勾选列表</b>）。
     *
     * <p><b>为什么必须有这个端点</b>：在它之前，{@code code_gen_file} 里有哪些文件，
     * 前端<b>没有任何地方可查</b>——只有详情（元数据）、{@code artifacts-rejected}（被拒明细）、
     * {@code outbox}（分支真实内容）和 {@code patch-bundle}（整包 zip）。没有清单，
     * 用户就没有地方勾文件，"按文件重做"在界面上根本没有入口。</p>
     *
     * <p><b>它必须是纯读</b>：不改状态、不写审计、不动 {@code updated_at}，与
     * {@code GET /code-gen/tasks/{id}/artifacts-rejected} 同一条规矩。一个"看一眼清单"
     * 就留下痕迹、改了任务行的端点，会让"这个任务什么时候被动过"永远说不清。</p>
     *
     * <p><b>返回码三档写死</b>：任务不存在 → 404；任务存在但零产物 → 200 + 空数组
     * （这是<b>默认形态</b>：纯自动闭环 ④→⑧ 只写 {@code artifact_result}，不进
     * {@code code_gen_file}）；有产物 → 200 + 列表。<b>不许</b>用 404 表达"任务在、但没产物"。</p>
     *
     * <p><b>权限点取 {@code codegen:run}</b>（发起生成的人）：勾选重做是"再生成一次"的前置动作，
     * 与 {@code POST .../retry} 同一类。列表<b>不含</b>正文，泄露面只有路径与哈希——
     * 正文仍由 {@code patch-bundle}（{@code codegen:run}/{@code codegen:verify-branch}）负责。</p>
     */
    @GetMapping("/code-gen/tasks/{id}/files")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<List<CodeGenFileVO>> files(@PathVariable Long id) {
        return ApiResponse.ok(fileLevelRetryService.listFiles(id));
    }

    /**
     * 40b. 按文件粒度重做（P0-2）：勾选 1..N 个路径，只让模型重写这几个，就地合并回同一批产物。
     *
     * <p><b>与 {@code POST .../retry}（39）是两件事</b>：那一条重置轮次、走整任务生成重跑一遍，
     * 会把<b>全部</b>产物换成新的一版；这一条只动被勾选的路径，未勾选行<b>逐字节不动</b>。</p>
     *
     * <p><b>五个 409 的含义各不相同，文案必须分开</b>：</p>
     * <ul>
     *   <li>状态已推进到仓库（已推送/已建 MR/评审中/已核实）→ 拒绝，并给两条出路（新建任务重生成 / 走提交流程）；</li>
     *   <li>任务没有落库产物 → 拒绝（这是"没跑过平台生成"，不是"重做失败"）；</li>
     *   <li>勾选路径在产物里取不到上一版 → 拒绝并<b>点名全部缺失路径</b>，此时一次模型都没调；</li>
     *   <li>次数用尽 → 拒绝，出路是「整任务重新生成」，<b>不说"稍后再试"</b>；</li>
     *   <li>同需求正在生成/重做（同一把需求级锁）→ 拒绝，避免"各拿一份旧版、后写覆盖先写"。</li>
     * </ul>
     *
     * <p><b>不新增第二个写入口</b>：产物只经 {@code GeneratedFileStore.applyRetriedFiles} 就地合并，
     * {@code artifact_result} 一行都不碰（那是自动闭环的门禁依据）。</p>
     */
    @PostMapping("/code-gen/tasks/{id}/retry-files")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<FileRetryVO> retryFiles(@PathVariable Long id,
                                               @RequestBody FileRetryRequest request) {
        User user = currentUser();
        return ApiResponse.ok(fileLevelRetryService.retryFiles(id, user.getId(), user.getName(), request));
    }

    /**
     * 41. 读某任务的改动计划（P0-1，<b>纯读</b>）。
     *
     * <p><b>没有计划时返回 {@code data: null} 而不是 404</b>：开关关闭、模式B、
     * 以及"还没出计划"都是正常形态。把它做成 404 会让前端无法区分
     * "这个任务没有计划"与"接口坏了"，而前者不该在页面上显示任何报错。</p>
     */
    @GetMapping("/code-gen/tasks/{id}/change-plan")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<ChangePlanVO> changePlanOfTask(@PathVariable Long id) {
        return ApiResponse.ok(changePlanService.getByTask(id));
    }

    /** 41a. 按 id 读改动计划；不存在 → 404。 */
    @GetMapping("/code-gen/change-plans/{id}")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<ChangePlanVO> changePlan(@PathVariable Long id) {
        return ApiResponse.ok(changePlanService.get(id));
    }

    /**
     * 41b. 确认改动计划并继续生成。
     *
     * <p><b>幂等</b>：重复确认不会第二次生成——服务层用条件 UPDATE 抢占，
     * 抢不到就直接返回当前状态（P0-1 设计 §3.5）。调用方不需要自己防连点，
     * 但前端仍然要禁用按钮：让用户看见"我以为点成了两次"本身就是体验缺陷。</p>
     */
    @PostMapping("/code-gen/change-plans/{id}/confirm")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<ChangePlanVO> confirmChangePlan(@PathVariable Long id,
                                                       @RequestBody ChangePlanConfirmRequest request) {
        User user = currentUser();
        return ApiResponse.ok(changePlanService.confirm(id, request, user.getId(), user.getName()));
    }

    /** 41c. 放弃改动计划：任务置 {@code TERMINATED}，<b>不调任何模型</b>。 */
    @PostMapping("/code-gen/change-plans/{id}/abandon")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<ChangePlanVO> abandonChangePlan(@PathVariable Long id) {
        User user = currentUser();
        return ApiResponse.ok(changePlanService.abandon(id, user.getId(), user.getName()));
    }

    /**
     * 42. 读某任务的 MR 评审意见（P0-3，<b>纯读</b>）。
     *
     * <p><b>只读的三条纪律</b>：不写 {@code code_gen_task}（{@code status}/{@code updated_at} 调前调后
     * 必须一致，AC18）、不写 {@code mr_review_note}、不向 GitLab 发任何请求。
     * 一个"看一眼意见"就留下痕迹、改了任务行的端点，会让"这个任务什么时候被动过"永远说不清。</p>
     *
     * <p><b>数据来自哪里</b>：只读库里已镜像的行。GitLab 上已有、平台还没收到（webhook 漏收）时，
     * 本接口<b>看不到</b>它们——那是 {@code POST .../mr-review-notes/sync} 的职责。
     * 页面必须把这两件事分开显示（"0 条意见" ≠ "读失败了"）。</p>
     *
     * <p><b>任务没有关联 MR</b> → 409 + 一句可执行的出路，不是空列表：
     * 空列表会让面板显示"这条 MR 上暂时没有评审意见"，而此刻根本还没有 MR。</p>
     *
     * <p><b>权限点 {@code codegen:review-note:read} 与同步共用</b>：能看的人本来就能点同步，
     * 分成两个权限点只会让客户在角色配置里勾两次、漏勾一次就"看得到但不能刷新"。
     * 注意它是<b>三段式</b>（本仓首次破例），迁移 V49 里写了理由，不要"顺手改回两段式"。</p>
     */
    @GetMapping("/code-gen/tasks/{taskId}/mr-review-notes")
    @PreAuthorize("hasAuthority('codegen:review-note:read')")
    public ApiResponse<MrReviewNotePageVO> mrReviewNotes(@PathVariable Long taskId,
                                                         @RequestParam(defaultValue = "1") int page,
                                                         @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(mrReviewNoteService.listForTask(taskId, page, size));
    }

    /**
     * 43. 手工同步一次（P0-3）：按任务拉 GitLab discussions 并幂等落库。
     *
     * <p><b>幂等</b>：重复点不出重复行（AC9：紧接着再点一次返回 {@code inserted=0, updated=0}）；
     * <b>本版没有 60s 限流</b>——AC9 要求第二次必须成功，与"同任务 60s 最多一次"直接互斥，
     * 限流留 P1（设计 §八-2）。</p>
     *
     * <p><b>失败不写半截</b>：服务层一次事务内"先拉完再写"，拉取失败直接抛，
     * 响应 {@code data:null}（因此天然不含 {@code syncedAt}），页面据这一点区分
     * "同步失败"与"同步成功但 0 条"（AC11）。</p>
     *
     * <p><b>不写 {@code code_gen_task}</b>：本接口不推进任何状态（AC18）。它的产物只有
     * {@code mr_review_note} 的行，以及那行上的 {@code source=MANUAL_SYNC} 标记（US4）。</p>
     */
    @PostMapping("/code-gen/tasks/{taskId}/mr-review-notes/sync")
    @PreAuthorize("hasAuthority('codegen:review-note:read')")
    public ApiResponse<MrReviewNoteSyncVO> syncMrReviewNotes(@PathVariable Long taskId) {
        return ApiResponse.ok(mrReviewNoteService.syncForTask(taskId));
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
        //
        // 【P0-2 同源】"能不能导出补丁包"与"能不能按文件重做"是<b>同一个事实</b>（库里有没有产物），
        // 因此两者必须从<b>同一个方法</b>派生（FileLevelRetryService.filesAvailable → countByTask）。
        // 之前这里直连 PatchBundleService.hasArtifacts、重做入口另查一次计数——两处查询就是两处口径，
        // 而"今天恰好一致、明天一定分叉"正是这类代码的宿命（FAILED 既可能是没产物，也可能是
        // 平台代 push 失败而产物完好）。前端判据也只用这一个值，不要自己再推一遍。
        return CodeGenTaskVO.of(task, repoName, retryableState,
                fileLevelRetryService.filesAvailable(task.getId()));
    }
}
