package com.bank.aird.controller;

import com.bank.aird.ai.AiRunQueryService;
import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.ai.AiExecutionVO;
import com.bank.aird.dto.repo.PageVO;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * AI 执行留痕只读接口（方案 §8）。
 *
 * <p>存在的意义：产品核出的现状问题是「{@code SkillExecutionLog} 有完整字段但<b>没有对外接口</b>，
 * 前端完全看不到」——而"一眼可见真实生效"必须靠它（阶段 / Skill 版本 / 模型 / token / 耗时 /
 * 解析级别 / 是否需人工核对）。</p>
 *
 * <p>响应永不包含 key 或请求头；列表不回大字段，详情截断。</p>
 */
@RestController
@RequestMapping("/api/v1/ai")
public class AiExecutionController extends BaseController {

    private final AiRunQueryService aiRunQueryService;

    public AiExecutionController(AiRunQueryService aiRunQueryService) {
        this.aiRunQueryService = aiRunQueryService;
    }

    /**
     * 执行记录分页。
     *
     * @param requirementId 需求 ID（必填）
     * @param stage         可选，{@code SkillStageEnum}（如 {@code SPEC_GENERATE}）
     * @param aiMode        可选，{@code MOCK} / {@code REAL}
     * @param page          1 起（越界钳制）
     * @param size          默认 20，上限 100（越界钳制）
     */
    @GetMapping("/executions")
    public ApiResponse<PageVO<AiExecutionVO>> executions(
            @RequestParam Long requirementId,
            @RequestParam(required = false) String stage,
            @RequestParam(required = false) String aiMode,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(aiRunQueryService.page(requirementId, stage, aiMode, page, size));
    }

    /** 执行记录详情（含 prompt 与模型输出，均截断）。 */
    @GetMapping("/executions/{id}")
    public ApiResponse<AiExecutionVO> execution(@PathVariable Long id) {
        return ApiResponse.ok(aiRunQueryService.detail(id));
    }

    /** 按阶段聚合的 token 成本（支撑"按阶段看成本"）。 */
    @GetMapping("/executions/cost")
    public ApiResponse<Map<String, Object>> cost(@RequestParam Long requirementId) {
        return ApiResponse.ok(aiRunQueryService.costByStage(requirementId));
    }
}
