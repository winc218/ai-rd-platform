package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.service.ArtifactResultService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 文件级结果控制器（⑤ 点击文件名展开明细，懒加载）。
 */
@RestController
@RequestMapping("/api/v1/artifact-results")
public class ArtifactResultController extends BaseController {

    private final ArtifactResultService artifactResultService;

    public ArtifactResultController(ArtifactResultService artifactResultService) {
        this.artifactResultService = artifactResultService;
    }

    /** 明细懒加载（详细评审记录/失败用例明细）。 */
    @GetMapping("/{id}/detail")
    public ApiResponse<Map<String, Object>> detail(@PathVariable Long id) {
        return ApiResponse.ok(artifactResultService.detail(id));
    }
}
