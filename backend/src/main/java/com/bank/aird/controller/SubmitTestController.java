package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.service.SubmitTestService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 提测管理控制器（特性级 12/13 阶段，独立页面）。
 */
@RestController
@RequestMapping("/api/v1")
public class SubmitTestController extends BaseController {

    private final SubmitTestService submitTestService;

    public SubmitTestController(SubmitTestService submitTestService) {
        this.submitTestService = submitTestService;
    }

    /** 按特性列出（含 8 阶段完成情况 / 提测状态 / UAT 状态 / 置灰原因），支持状态筛选。 */
    @GetMapping("/submit-tests")
    public ApiResponse<List<Map<String, Object>>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long requirementId,
            @RequestParam(required = false) String keyword) {
        return ApiResponse.ok(submitTestService.list(status, requirementId, keyword, currentUserId()));
    }

    /** 需求级提测进度汇总（需求详情顶部「X/Y 特性已提测」）。 */
    @GetMapping("/requirements/{id}/submit-test-summary")
    public ApiResponse<Map<String, Object>> summary(@PathVariable Long id) {
        return ApiResponse.ok(submitTestService.summaryOfRequirement(id));
    }
}
