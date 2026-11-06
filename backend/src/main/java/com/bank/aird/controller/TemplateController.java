package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.enums.TemplateType;
import com.bank.aird.service.TemplateService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * 模板管理控制器（两类分页签：需求说明书模板 / 需求规格说明书模板；仅平台管理员）。
 */
@RestController
@RequestMapping("/api/v1/templates")
public class TemplateController extends BaseController {

    private final TemplateService templateService;

    public TemplateController(TemplateService templateService) {
        this.templateService = templateService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('menu:template')")
    public ApiResponse<List<Map<String, Object>>> list(@RequestParam String type) {
        return ApiResponse.ok(templateService.listByType(TemplateType.valueOf(type)));
    }

    @PostMapping(consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('template:manage')")
    public ApiResponse<Object> upload(@RequestParam String type,
                                      @RequestParam(required = false) String name,
                                      @RequestParam("file") MultipartFile file) throws IOException {
        return ApiResponse.ok(templateService.upload(
                TemplateType.valueOf(type), name, file, currentUserId()));
    }

    @PutMapping("/{id}/default")
    @PreAuthorize("hasAuthority('template:manage')")
    public ApiResponse<Object> setDefault(@PathVariable Long id) {
        return ApiResponse.ok(templateService.setDefault(id));
    }

    @PutMapping("/{id}/status")
    @PreAuthorize("hasAuthority('template:manage')")
    public ApiResponse<Object> setStatus(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(templateService.setActive(id, Boolean.TRUE.equals(body.get("active"))));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('template:manage')")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        templateService.delete(id);
        return ApiResponse.ok();
    }
}
