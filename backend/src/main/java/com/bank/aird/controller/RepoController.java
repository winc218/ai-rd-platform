package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.dto.repo.RepoModuleRequest;
import com.bank.aird.dto.repo.RepoModuleVO;
import com.bank.aird.dto.repo.RepoOptionVO;
import com.bank.aird.dto.repo.RepoStatusRequest;
import com.bank.aird.dto.repo.RepoUpdateRequest;
import com.bank.aird.dto.repo.RepoVO;
import com.bank.aird.entity.Repo;
import com.bank.aird.service.repo.RepoModuleService;
import com.bank.aird.service.repo.RepoService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 仓库注册中心控制器（对齐 07 §9.1 / PRD §4G）。
 *
 * <p>「仓库管理」为系统管理下菜单，仅平台管理员（权限点 {@code repo:manage}）可见/可操作。</p>
 */
@RestController
@RequestMapping("/api/v1/repos")
public class RepoController extends BaseController {

    private final RepoService repoService;
    private final RepoModuleService repoModuleService;

    public RepoController(RepoService repoService, RepoModuleService repoModuleService) {
        this.repoService = repoService;
        this.repoModuleService = repoModuleService;
    }

    // ---------- 仓库 ----------

    /**
     * 仓库下拉选项（<b>低权限</b>：仅需登录，无 {@code repo:manage} 亦可访问）。
     *
     * <p>用于关联/交付设定等选择场景（修复：需求管理员无 {@code repo:manage} 时仓库下拉为空的 403）。
     * 参照既有 {@code GET /users/options} 模式，仅返回<b>启用</b>仓库的最小非敏感字段集；
     * <b>不放宽</b> {@code GET /repos} 列表本身的权限。</p>
     */
    @GetMapping("/options")
    public ApiResponse<List<RepoOptionVO>> options() {
        return ApiResponse.ok(repoService.options());
    }

    /** 仓库列表（关键词/类型/状态）。 */
    @GetMapping
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<List<RepoVO>> list(@RequestParam(required = false) String keyword,
                                          @RequestParam(required = false) String type,
                                          @RequestParam(required = false) String status) {
        return ApiResponse.ok(repoService.list(keyword, type, status));
    }

    /** 仓库详情（含模块数/档案状态）。 */
    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<RepoVO> detail(@PathVariable Long id) {
        return ApiResponse.ok(repoService.toVO(repoService.getOrThrow(id)));
    }

    /** 新建仓库。 */
    @PostMapping
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<RepoVO> create(@RequestBody RepoCreateRequest request) {
        Repo repo = repoService.create(request);
        return ApiResponse.ok(repoService.toVO(repo));
    }

    /** 更新仓库。 */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<RepoVO> update(@PathVariable Long id, @RequestBody RepoUpdateRequest request) {
        Repo repo = repoService.update(id, request);
        return ApiResponse.ok(repoService.toVO(repo));
    }

    /** 变更状态（启停/索引态）。 */
    @PutMapping("/{id}/status")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<RepoVO> updateStatus(@PathVariable Long id, @RequestBody RepoStatusRequest request) {
        Repo repo = repoService.updateStatus(id, request.status());
        return ApiResponse.ok(repoService.toVO(repo));
    }

    /** 删除仓库（#48：被引用不可删；删除需二次确认 confirm=true）。 */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<Object> delete(@PathVariable Long id,
                                      @RequestParam(defaultValue = "false") boolean confirm) {
        repoService.delete(id, confirm);
        return ApiResponse.ok();
    }

    // ---------- 模块清单 ----------

    /** 模块清单。 */
    @GetMapping("/{id}/modules")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<List<RepoModuleVO>> modules(@PathVariable Long id) {
        return ApiResponse.ok(repoModuleService.list(id));
    }

    /** 新增模块。 */
    @PostMapping("/{id}/modules")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<RepoModuleVO> createModule(@PathVariable Long id, @RequestBody RepoModuleRequest request) {
        return ApiResponse.ok(RepoModuleVO.of(repoModuleService.create(id, request)));
    }

    /** 更新模块。 */
    @PutMapping("/{id}/modules/{mid}")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<RepoModuleVO> updateModule(@PathVariable Long id, @PathVariable Long mid,
                                                  @RequestBody RepoModuleRequest request) {
        return ApiResponse.ok(RepoModuleVO.of(repoModuleService.update(id, mid, request)));
    }

    /** 删除模块。 */
    @DeleteMapping("/{id}/modules/{mid}")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<Object> deleteModule(@PathVariable Long id, @PathVariable Long mid) {
        repoModuleService.delete(id, mid);
        return ApiResponse.ok();
    }

    /** 从全量索引自动导入模块清单（人工可再编辑）。 */
    @PostMapping("/{id}/modules/import")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<List<RepoModuleVO>> importModules(@PathVariable Long id) {
        return ApiResponse.ok(repoModuleService.importFromIndex(id).stream()
                .map(RepoModuleVO::of).toList());
    }
}
