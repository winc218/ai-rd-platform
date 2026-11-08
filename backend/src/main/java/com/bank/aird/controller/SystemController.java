package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.common.BusinessException;
import com.bank.aird.common.Constants;
import com.bank.aird.dto.audit.AuditLogVO;
import com.bank.aird.dto.repo.PageVO;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.ModelConfigService;
import com.bank.aird.service.TodoService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

/**
 * 待办工作台 / AI 模型配置 / 审计日志 控制器。
 */
@RestController
@RequestMapping("/api/v1")
public class SystemController extends BaseController {

    private final TodoService todoService;
    private final ModelConfigService modelConfigService;
    private final AuditLogService auditLogService;

    public SystemController(TodoService todoService, ModelConfigService modelConfigService,
                            AuditLogService auditLogService) {
        this.todoService = todoService;
        this.modelConfigService = modelConfigService;
        this.auditLogService = auditLogService;
    }

    // ---------- 我的待办 ----------

    @GetMapping("/todos")
    public ApiResponse<List<Map<String, Object>>> todos() {
        return ApiResponse.ok(todoService.todosOf(currentUser()));
    }

    // ---------- AI 模型配置 ----------

    @GetMapping("/model-configs")
    @PreAuthorize("hasAuthority('config:model') or hasAuthority('menu:model')")
    public ApiResponse<List<ModelConfig>> modelConfigs() {
        return ApiResponse.ok(modelConfigService.list());
    }

    @PostMapping("/model-configs")
    @PreAuthorize("hasAuthority('config:model')")
    public ApiResponse<ModelConfig> saveModelConfig(@RequestBody Map<String, Object> body) {
        return ApiResponse.ok(modelConfigService.save(
                body.get("id") == null ? null : ((Number) body.get("id")).longValue(),
                (String) body.get("name"), (String) body.get("baseUrl"),
                (String) body.get("apiKey"), (String) body.get("model"),
                Boolean.TRUE.equals(body.get("defaultFlag")),
                !Boolean.FALSE.equals(body.get("active"))));
    }

    @DeleteMapping("/model-configs/{id}")
    @PreAuthorize("hasAuthority('config:model')")
    public ApiResponse<Void> deleteModelConfig(@PathVariable Long id) {
        modelConfigService.delete(id);
        return ApiResponse.ok();
    }

    // ---------- 审计日志（只读 + 分页 + 检索；导出封顶） ----------

    /**
     * 审计日志分页（契约见方案 §5.1 / v1.1 §8.1）。
     *
     * <p>参数全部可选：{@code page} 1 起、{@code size} 默认 20 上限 100（越界钳制不报错）；
     * {@code requirementId} 精确匹配；{@code requirementKeyword} 编号/标题模糊（纯数字同时精确匹配 ID）；
     * {@code action} 动作码精确匹配；{@code from}/{@code to} 为 ISO-8601（带偏移，闭区间）。
     * 需求不存在/非法 ID 返回空页，不 404。</p>
     */
    @GetMapping("/audit-logs")
    @PreAuthorize("hasAuthority('menu:system')")
    public ApiResponse<PageVO<AuditLogVO>> auditLogs(
            @RequestParam(required = false) Long requirementId,
            @RequestParam(required = false) String requirementKeyword,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(auditLogService.page(page, size, requirementId,
                requirementKeyword, action, parseInstant(from, "from"), parseInstant(to, "to")));
    }

    /** ISO-8601（带偏移，如 2026-11-08T10:00:00+08:00 / ...Z）→ Instant；空串视为未传。 */
    private Instant parseInstant(String text, String field) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text.trim()).toInstant();
        } catch (DateTimeParseException ex) {
            throw new BusinessException(400,
                    "时间参数 " + field + " 非法，需 ISO-8601（如 2026-11-08T10:00:00+08:00）");
        }
    }

    /** 导出审计日志（JSON 附件）；支持按需求筛选，超 5 万条返回 400 要求分批导出。 */
    @GetMapping("/audit-logs/export")
    @PreAuthorize("hasAuthority('menu:system')")
    public ResponseEntity<byte[]> exportAuditLogs(@RequestParam(required = false) Long requirementId) {
        byte[] bytes = auditLogService.exportJson(requirementId, Constants.AUDIT_EXPORT_MAX_ROWS)
                .getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=audit-logs.json")
                .contentType(MediaType.APPLICATION_JSON)
                .body(bytes);
    }
}
