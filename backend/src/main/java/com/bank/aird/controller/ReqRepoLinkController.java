package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.repo.InferResultVO;
import com.bank.aird.dto.repo.RepoLinkOverrideRequest;
import com.bank.aird.dto.repo.RepoLinkRequest;
import com.bank.aird.dto.repo.RepoLinkVO;
import com.bank.aird.dto.repo.RepoScopeVO;
import com.bank.aird.entity.User;
import com.bank.aird.service.repo.RepoScopeResolver;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 需求/故事 ↔ 仓库关联控制器（AI 推测 + 人工指定 + 留痕 + 确认卡点，对齐 07 §9.4 / PRD §4H）。
 */
@RestController
@RequestMapping("/api/v1")
public class ReqRepoLinkController extends BaseController {

    private final RepoScopeResolver scopeResolver;

    public ReqRepoLinkController(RepoScopeResolver scopeResolver) {
        this.scopeResolver = scopeResolver;
    }

    // ---------- 需求级（粗定） ----------

    /** 需求关联仓库列表（含 AI 理由/置信度）。 */
    @GetMapping("/requirements/{id}/repo-links")
    public ApiResponse<List<RepoLinkVO>> listReqLinks(@PathVariable Long id) {
        return ApiResponse.ok(scopeResolver.listReqLinks(id));
    }

    /**
     * ④ 门禁状态（只读真源）：前端页头摘要 / ④ 面板 / ⑤ 模式选择 / 交付设定页统一读取。
     *
     * <p>权限与 {@code GET /requirements/{id}/repo-links} 一致（登录即可）；需求不存在 → 404。</p>
     */
    @GetMapping("/requirements/{id}/repo-scope")
    public ApiResponse<RepoScopeVO> repoScope(@PathVariable Long id) {
        return ApiResponse.ok(scopeResolver.scopeOf(id));
    }

    /** AI 自动推测需求级仓库（落库 ≥ 阈值，低于阈值仅建议）。 */
    @PostMapping("/requirements/{id}/repo-links/infer")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<InferResultVO> inferReqLinks(@PathVariable Long id) {
        return ApiResponse.ok(scopeResolver.inferForRequirement(id, currentUserId()));
    }

    /** 人工指定需求仓库（source=MANUAL，留痕）。 */
    @PostMapping("/requirements/{id}/repo-links")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<RepoLinkVO> addReqLink(@PathVariable Long id, @RequestBody RepoLinkRequest request) {
        return ApiResponse.ok(scopeResolver.toReqLinkVO(
                scopeResolver.addManualReqLink(id, request.repoId(), request.reason(), currentUserId())));
    }

    /** 移除需求仓库关联。 */
    @DeleteMapping("/requirements/{id}/repo-links/{linkId}")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<Object> removeReqLink(@PathVariable Long id, @PathVariable Long linkId) {
        scopeResolver.removeReqLink(id, linkId);
        return ApiResponse.ok();
    }

    /** 确认需求涉及仓库（人工卡点，⑤ 前置门禁，#46/#47）。 */
    @PostMapping("/requirements/{id}/repo-links/confirm")
    @PreAuthorize("hasAuthority('repo:link-confirm')")
    public ApiResponse<Map<String, Object>> confirmReqLinks(@PathVariable Long id) {
        User operator = currentUser();
        int count = scopeResolver.confirmLinks(id, operator.getId(), operator.getName());
        return ApiResponse.ok(Map.of("requirementId", id, "linkCount", count, "confirmed", true));
    }

    /** AI 建议 vs 人工修正留痕（审计视图，优化燃料）。 */
    @GetMapping("/requirements/{id}/repo-links/audit")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<List<Map<String, Object>>> auditReqLinks(@PathVariable Long id) {
        return ApiResponse.ok(scopeResolver.auditReqLinks(id));
    }

    // ---------- 故事级（精调） ----------

    /** 故事级关联（含命中模块）。 */
    @GetMapping("/user-stories/{id}/repo-links")
    public ApiResponse<List<RepoLinkVO>> listStoryLinks(@PathVariable Long id) {
        return ApiResponse.ok(scopeResolver.listStoryLinks(id));
    }

    /** AI 精调故事级仓库/模块。 */
    @PostMapping("/user-stories/{id}/repo-links/infer")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<InferResultVO> inferStoryLinks(@PathVariable Long id) {
        return ApiResponse.ok(scopeResolver.inferForStory(id, currentUserId()));
    }

    /** 人工指定故事仓库/模块。 */
    @PostMapping("/user-stories/{id}/repo-links")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<RepoLinkVO> addStoryLink(@PathVariable Long id, @RequestBody RepoLinkRequest request) {
        return ApiResponse.ok(scopeResolver.toStoryLinkVO(
                scopeResolver.addManualStoryLink(id, request.repoId(), request.modulePath(),
                        request.reason(), currentUserId())));
    }

    /** 移除故事仓库关联。 */
    @DeleteMapping("/user-stories/{id}/repo-links/{linkId}")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<Object> removeStoryLink(@PathVariable Long id, @PathVariable Long linkId) {
        scopeResolver.removeStoryLink(id, linkId);
        return ApiResponse.ok();
    }

    // ---------- 人工覆盖 ----------

    /** 人工覆盖 AI 建议（保留 aiSuggestedRepoJson 留痕）。 */
    @PutMapping("/repo-links/{linkId}/override")
    @PreAuthorize("hasAuthority('codegen:run')")
    public ApiResponse<RepoLinkVO> overrideLink(@PathVariable Long linkId,
                                                @RequestBody RepoLinkOverrideRequest request) {
        return ApiResponse.ok(scopeResolver.overrideLink(linkId, request.repoId(),
                request.modulePath(), currentUserId()));
    }
}
