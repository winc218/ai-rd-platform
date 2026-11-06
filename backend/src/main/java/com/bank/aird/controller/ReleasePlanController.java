package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.entity.ReleasePlan;
import com.bank.aird.enums.ItemTypeEnum;
import com.bank.aird.service.ReleaseService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 投产计划控制器：CRUD + 三层级加入（级联 selectable）+ 逐项删除 + 状态推进 + 双版本 HTML 导出。
 */
@RestController
@RequestMapping("/api/v1/release-plans")
public class ReleasePlanController extends BaseController {

    private final ReleaseService releaseService;

    public ReleasePlanController(ReleaseService releaseService) {
        this.releaseService = releaseService;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list() {
        return ApiResponse.ok(releaseService.list());
    }

    @PostMapping
    @PreAuthorize("hasAuthority('release:create')")
    public ApiResponse<Object> create(@RequestBody Map<String, String> body) {
        ReleasePlan plan = releaseService.create(body.get("name"),
                body.get("releaseDate") == null || body.get("releaseDate").isBlank()
                        ? null : LocalDate.parse(body.get("releaseDate")),
                currentUser());
        return ApiResponse.ok(releaseService.toVO(plan));
    }

    @GetMapping("/{id}")
    public ApiResponse<Object> detail(@PathVariable Long id) {
        return ApiResponse.ok(Map.of(
                "plan", releaseService.toVO(releaseService.getOrThrow(id)),
                "items", releaseService.itemsTree(id)));
    }

    /** 三层级候选树（加入投产项弹窗）：只含尚可加入的对象，已加入本计划/其他计划的对象直接隐藏。 */
    @GetMapping("/{id}/selectable-tree")
    public ApiResponse<List<Map<String, Object>>> selectableTree(@PathVariable Long id) {
        return ApiResponse.ok(releaseService.selectableTree(id));
    }

    /** 加入投产项（需求/特性/故事三层级，自动带全下级）。 */
    @PostMapping("/{id}/items")
    @PreAuthorize("hasAuthority('release:item')")
    public ApiResponse<Void> addItem(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        releaseService.addItem(id, ItemTypeEnum.valueOf((String) body.get("itemType")),
                ((Number) body.get("itemId")).longValue(), currentUser());
        return ApiResponse.ok();
    }

    /** 逐项删除（与批量加入解耦；hover 显示 ×）。 */
    @DeleteMapping("/{id}/items/{itemId}")
    @PreAuthorize("hasAuthority('release:item')")
    public ApiResponse<Void> removeItem(@PathVariable Long id, @PathVariable Long itemId) {
        releaseService.removeItem(id, itemId, currentUser());
        return ApiResponse.ok();
    }

    @GetMapping("/{id}/items")
    public ApiResponse<List<Map<String, Object>>> items(@PathVariable Long id) {
        return ApiResponse.ok(releaseService.itemsTree(id));
    }

    /** 状态推进（状态列直接推进按钮）：submit/confirm/reject/release/archive/cancel。 */
    @PostMapping("/{id}/advance")
    @PreAuthorize("hasAuthority('release:advance')")
    public ApiResponse<Object> advance(@PathVariable Long id, @RequestBody Map<String, String> body) {
        return ApiResponse.ok(releaseService.toVO(
                releaseService.advance(id, body.get("action"), currentUser())));
    }

    /** 导出 HTML（双版本自动判定；?mode=dev|business 可覆盖）。 */
    @PostMapping("/{id}/export-html")
    @PreAuthorize("hasAuthority('release:export-html')")
    public ApiResponse<Map<String, Object>> exportHtml(@PathVariable Long id,
                                                       @RequestParam(required = false) String mode) {
        return ApiResponse.ok(releaseService.exportHtml(id, mode, currentUser()));
    }
}
