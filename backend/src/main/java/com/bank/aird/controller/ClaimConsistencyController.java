package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.claim.ConsistencyCheckRequest;
import com.bank.aird.dto.claim.ConsistencyCheckResultVO;
import com.bank.aird.service.claim.ClaimConsistencyInspector;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认领一致性巡检控制器（对齐 07 §21 接口 70、§18.8.2）。
 *
 * <p>比对「平台认领状态」与「GitLab MR 实际状态」，不一致即告警 + 审计留痕；
 * 含「未认领却已合并」的绕过检测。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class ClaimConsistencyController extends BaseController {

    private final ClaimConsistencyInspector claimConsistencyInspector;

    public ClaimConsistencyController(ClaimConsistencyInspector claimConsistencyInspector) {
        this.claimConsistencyInspector = claimConsistencyInspector;
    }

    /** 70. 认领一致性巡检（`{requirementId?,repoId?}`）。 */
    @PostMapping("/claim/consistency-check/run")
    @PreAuthorize("hasAuthority('claim:consistency-check')")
    public ApiResponse<ConsistencyCheckResultVO> run(@RequestBody(required = false) ConsistencyCheckRequest request) {
        Long requirementId = request == null ? null : request.requirementId();
        Long repoId = request == null ? null : request.repoId();
        return ApiResponse.ok(claimConsistencyInspector.run(requirementId, repoId));
    }
}
