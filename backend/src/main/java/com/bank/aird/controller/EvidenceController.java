package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.evidence.EvidenceAssessment;
import com.bank.aird.entity.Requirement;
import com.bank.aird.service.evidence.EvidenceFactsCollector;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 证据等级查询（26 号文 §3 / 设计 §5.2）。
 *
 * <p><b>只读、不写库、不调外部 API</b>：等级是派生量，查询路径里既不能写业务表，也不能触发
 * 回查/取树（那会让一次页面刷新变成一次外部调用风暴，设计 §5.3）。这个控制器只做两件事：
 * 404 判定 + 把收集器的结果摊平。</p>
 *
 * <p><b>权限</b>：与需求详情同权（不加 {@code @PreAuthorize}）。理由：开发人员要能看到自己 ⑤⑥⑦
 * 的证据等级，否则只会去群里问；而它读的全是该用户本来就能看到的需求数据。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class EvidenceController {

    private final EvidenceFactsCollector factsCollector;

    public EvidenceController(EvidenceFactsCollector factsCollector) {
        this.factsCollector = factsCollector;
    }

    /**
     * 需求下 8 个阶段的证据等级与身份锚。
     *
     * @param id 需求 ID
     * @return 按阶段顺序的 8 条结论（等级最低 E0，永不为 null）
     */
    @GetMapping("/requirements/{id}/evidence")
    public ApiResponse<List<EvidenceAssessment>> evidenceOfRequirement(@PathVariable Long id) {
        Requirement requirement = factsCollector.findRequirement(id)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + id));
        return ApiResponse.ok(factsCollector.flatten(factsCollector.collectAll(requirement.getId())));
    }
}
