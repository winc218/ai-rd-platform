package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.codegen.CrossRepoSubmitRequest;
import com.bank.aird.dto.codegen.CrossRepoSubmitResponse;
import com.bank.aird.dto.codegen.RepoDependencyCreateRequest;
import com.bank.aird.dto.codegen.RepoDependencyVO;
import com.bank.aird.dto.codegen.RepoReleaseGateVO;
import com.bank.aird.dto.codegen.UpdateDependencyStatusRequest;
import com.bank.aird.entity.User;
import com.bank.aird.service.codegen.CrossRepoCoordinator;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 跨仓库协调控制器（对齐 07 §9.6 接口 40~43 + PRD §4K）。
 *
 * <p>接口：变更依赖列表/新增/状态更新；同需求跨仓库统一提交（返回 {@code xrepoGroupId}）。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class CrossRepoController extends BaseController {

    private final CrossRepoCoordinator crossRepoCoordinator;

    public CrossRepoController(CrossRepoCoordinator crossRepoCoordinator) {
        this.crossRepoCoordinator = crossRepoCoordinator;
    }

    /** 40. 跨仓库变更依赖列表。 */
    @GetMapping("/requirements/{id}/repo-dependencies")
    public ApiResponse<List<RepoDependencyVO>> dependencies(@PathVariable Long id) {
        return ApiResponse.ok(crossRepoCoordinator.listDependencies(id));
    }

    /** 41. 新增跨仓库变更依赖。 */
    @PostMapping("/requirements/{id}/repo-dependencies")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<RepoDependencyVO> addDependency(@PathVariable Long id,
                                                       @RequestBody RepoDependencyCreateRequest request) {
        User user = currentUser();
        return ApiResponse.ok(crossRepoCoordinator.addDependency(id, request, user.getId()));
    }

    /** 42. 更新依赖状态（目标态 SYNCED）。 */
    @PutMapping("/repo-dependencies/{id}/status")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<RepoDependencyVO> updateDependencyStatus(@PathVariable Long id,
                                                                @RequestBody UpdateDependencyStatusRequest request) {
        User user = currentUser();
        return ApiResponse.ok(crossRepoCoordinator.updateDependencyStatus(id,
                request == null ? null : request.status(), user.getId()));
    }

    /** 43. 同需求跨仓库统一提交（返回 xrepoGroupId）。 */
    @PostMapping("/requirements/{id}/code-gen/cross-repo-submit")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<CrossRepoSubmitResponse> crossRepoSubmit(@PathVariable Long id,
                                                                @RequestBody CrossRepoSubmitRequest request) {
        User user = currentUser();
        CrossRepoSubmitResponse response = crossRepoCoordinator.submitCrossRepo(id,
                request == null ? null : request.repoIds(),
                request == null ? null : request.mode(),
                request == null ? null : request.strategy(),
                user.getId(), user.getName());
        return ApiResponse.ok(response);
    }

    /**
     * 43b. 放行门槛只读检查。
     *
     * <p><b>为什么单独开一个端点</b>：门槛原本只作为「统一提交」的响应字段返回，
     * 于是「我只想看一眼各仓库就绪没有」必须先真的发起一次生成与建 MR——一次读操作被绑上了
     * 生成、推送、建 MR 三件写动作。隔离之后这个问题更明显：多份产物时到底算哪一份就绪，
     * 正是最需要先看清的东西。</p>
     *
     * <p><b>刻意不接收 {@code strategy} 参数</b>：{@code checkReleaseGate(id, strategy)} 里的
     * 覆盖会写进进程内需求级配置（见 {@code resolveStrategy}），GET 带参数就会变成
     * 「读一次顺手改了下次的判定口径」。要看别的策略请走提交接口显式指定。</p>
     *
     * <p>权限与其它只读端点一致（登录即可）：就绪清单不含源码，只有仓库键与状态。</p>
     */
    @GetMapping("/requirements/{id}/code-gen/release-gate")
    public ApiResponse<RepoReleaseGateVO> releaseGate(@PathVariable Long id) {
        return ApiResponse.ok(crossRepoCoordinator.checkReleaseGate(id));
    }
}
