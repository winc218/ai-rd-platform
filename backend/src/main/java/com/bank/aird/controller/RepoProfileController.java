package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.repo.ProfileConfirmRequest;
import com.bank.aird.dto.repo.RepoProfileDraftVO;
import com.bank.aird.dto.repo.RepoProfileVO;
import com.bank.aird.entity.RepoProfile;
import com.bank.aird.entity.RepoProfileDraft;
import com.bank.aird.service.repo.RepoProfileGenerator;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 仓库档案控制器（结构化，AI 草拟 + 人工确认，对齐 07 §9.2 / PRD §4I.2）。
 *
 * <p>草拟权限 {@code repo:manage}；确认权限 {@code repo:profile-confirm}（授平台管理员/架构师，#39）。</p>
 */
@RestController
@RequestMapping("/api/v1/repos/{id}/profile")
public class RepoProfileController extends BaseController {

    private final RepoProfileGenerator profileGenerator;

    public RepoProfileController(RepoProfileGenerator profileGenerator) {
        this.profileGenerator = profileGenerator;
    }

    /** AI 草拟档案（人工触发，生成待确认草稿）。 */
    @PostMapping("/draft")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<RepoProfileDraftVO> draft(@PathVariable Long id) {
        RepoProfileDraft draft = profileGenerator.generateDraft(id);
        return ApiResponse.ok(profileGenerator.toDraftVO(draft));
    }

    /** 当前待确认草稿（可空）。 */
    @GetMapping("/draft/current")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<RepoProfileDraftVO> currentDraft(@PathVariable Long id) {
        return ApiResponse.ok(profileGenerator.toDraftVO(profileGenerator.currentDraft(id)));
    }

    /** 人工确认并固化档案（humanConfirmed=true，version+1）。 */
    @PostMapping("/confirm")
    @PreAuthorize("hasAuthority('repo:profile-confirm')")
    public ApiResponse<RepoProfileVO> confirm(@PathVariable Long id,
                                              @RequestBody(required = false) ProfileConfirmRequest request) {
        Long draftId = request == null ? null : request.draftId();
        var editedContent = request == null ? null : request.editedContent();
        RepoProfile profile = profileGenerator.confirm(id, draftId, editedContent, currentUserId());
        return ApiResponse.ok(profileGenerator.toProfileVO(profile));
    }

    /** 当前已确认档案（推理基线）。 */
    @GetMapping
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<RepoProfileVO> active(@PathVariable Long id) {
        return ApiResponse.ok(profileGenerator.toProfileVO(profileGenerator.activeProfile(id)));
    }

    /** 档案版本历史。 */
    @GetMapping("/history")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<List<RepoProfileVO>> history(@PathVariable Long id) {
        return ApiResponse.ok(profileGenerator.history(id).stream()
                .map(profileGenerator::toProfileVO).toList());
    }
}
