package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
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

    // ---------- 审计日志（只读 + 导出） ----------

    @GetMapping("/audit-logs")
    @PreAuthorize("hasAuthority('menu:system')")
    public ApiResponse<Object> auditLogs(@RequestParam(required = false) Long requirementId) {
        return ApiResponse.ok(requirementId == null
                ? auditLogService.listAll() : auditLogService.listByRequirement(requirementId));
    }

    @GetMapping("/audit-logs/export")
    @PreAuthorize("hasAuthority('menu:system')")
    public ResponseEntity<byte[]> exportAuditLogs() {
        byte[] bytes = auditLogService.exportJson().getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=audit-logs.json")
                .contentType(MediaType.APPLICATION_JSON)
                .body(bytes);
    }
}
