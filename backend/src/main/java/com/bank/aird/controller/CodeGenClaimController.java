package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.claim.ClaimDetailVO;
import com.bank.aird.dto.claim.ClaimExceptionDisposeRequest;
import com.bank.aird.dto.claim.ClaimRemindRecordVO;
import com.bank.aird.dto.claim.MrApprovalRecordVO;
import com.bank.aird.dto.claim.PendingClaimVO;
import com.bank.aird.dto.claim.RequirementClaimsVO;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.User;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.service.claim.ClaimReminderService;
import com.bank.aird.service.claim.CodeGenClaimService;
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
 * 认领（approve 卡点）控制器（对齐 07 §21.4 接口 55~62）。
 *
 * <p>平台<b>不暴露 approve 按钮</b>：认领由牵头人在 GitLab approve、平台回查感知触发（§18.3）；
 * 本控制器仅提供认领状态查询、手动回查（应急）、异常处置（管理员）、催办。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class CodeGenClaimController extends BaseController {

    private final CodeGenClaimService codeGenClaimService;
    private final ClaimReminderService claimReminderService;
    private final RepoRepository repoRepository;

    public CodeGenClaimController(CodeGenClaimService codeGenClaimService,
                                  ClaimReminderService claimReminderService,
                                  RepoRepository repoRepository) {
        this.codeGenClaimService = codeGenClaimService;
        this.claimReminderService = claimReminderService;
        this.repoRepository = repoRepository;
    }

    /** 55. 认领详情（状态/等待天数/MR/approve 人/时间）。 */
    @GetMapping("/code-gen/tasks/{id}/claim")
    public ApiResponse<ClaimDetailVO> claim(@PathVariable Long id) {
        return ApiResponse.ok(codeGenClaimService.detail(id));
    }

    /** 56. 需求下各仓库认领状态（汇总 + 门槛满足情况）。 */
    @GetMapping("/requirements/{id}/claims")
    public ApiResponse<RequirementClaimsVO> claimsOfRequirement(@PathVariable Long id) {
        return ApiResponse.ok(codeGenClaimService.claimsOfRequirement(id));
    }

    /** 57. 手动触发 approve 状态回查（应急/排查）。 */
    @PostMapping("/code-gen/tasks/{id}/claim/refresh")
    @PreAuthorize("hasAuthority('claim:manage')")
    public ApiResponse<ClaimDetailVO> refresh(@PathVariable Long id) {
        return ApiResponse.ok(codeGenClaimService.refreshClaim(id, CodeGenClaimService.SRC_MANUAL));
    }

    /** 58. approve 回查记录。 */
    @GetMapping("/code-gen/tasks/{id}/mr-approval-records")
    @PreAuthorize("hasAuthority('claim:manage')")
    public ApiResponse<List<MrApprovalRecordVO>> approvalRecords(@PathVariable Long id) {
        return ApiResponse.ok(codeGenClaimService.approvalRecords(id).stream()
                .map(MrApprovalRecordVO::of).toList());
    }

    /** 59. 认领异常处置（管理员，留痕）。 */
    @PostMapping("/code-gen/tasks/{id}/claim/exception-dispose")
    @PreAuthorize("hasAuthority('claim:manage')")
    public ApiResponse<ClaimDetailVO> dispose(@PathVariable Long id,
                                              @RequestBody ClaimExceptionDisposeRequest request) {
        User user = currentUser();
        return ApiResponse.ok(codeGenClaimService.disposeException(id, request.action(),
                request.comment(), user.getId(), user.getName()));
    }

    /** 60. 手动催办一次（写 ClaimRemindRecord，独立轮次）。 */
    @PostMapping("/code-gen/tasks/{id}/remind")
    @PreAuthorize("hasAuthority('claim:remind')")
    public ApiResponse<List<ClaimRemindRecordVO>> remind(@PathVariable Long id) {
        User user = currentUser();
        return ApiResponse.ok(claimReminderService.remindManual(id, user.getId(), user.getName())
                .stream().map(ClaimRemindRecordVO::of).toList());
    }

    /** 61. 催办记录。 */
    @GetMapping("/code-gen/tasks/{id}/remind-records")
    @PreAuthorize("hasAuthority('claim:manage')")
    public ApiResponse<List<ClaimRemindRecordVO>> remindRecords(@PathVariable Long id) {
        return ApiResponse.ok(claimReminderService.records(id).stream()
                .map(ClaimRemindRecordVO::of).toList());
    }

    /** 62. 未认领超时筛选（运营排查，PRD US-E2）。 */
    @GetMapping("/requirements/claims/pending")
    @PreAuthorize("hasAuthority('claim:manage')")
    public ApiResponse<List<PendingClaimVO>> pending(@RequestParam(defaultValue = "0") int minWaitDays,
                                                     @RequestParam(defaultValue = "0") int page,
                                                     @RequestParam(defaultValue = "20") int size) {
        List<CodeGenTask> tasks = codeGenClaimService.pendingClaims(minWaitDays);
        int from = Math.max(0, page) * Math.max(1, size);
        int to = Math.min(tasks.size(), from + Math.max(1, size));
        List<PendingClaimVO> vos = tasks.subList(Math.min(from, tasks.size()), to).stream()
                .map(t -> PendingClaimVO.of(t,
                        repoRepository.findById(t.getRepoId()).map(r -> r.getName()).orElse(null),
                        codeGenClaimService.waitDays(t)))
                .toList();
        return ApiResponse.ok(vos);
    }
}
