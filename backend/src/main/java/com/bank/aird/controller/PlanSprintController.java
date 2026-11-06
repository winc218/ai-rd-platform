package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.entity.RequirementPlan;
import com.bank.aird.entity.Sprint;
import com.bank.aird.enums.MeetingType;
import com.bank.aird.service.*;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 需求计划 / 迭代 / 产品 Backlog 控制器。
 */
@RestController
@RequestMapping("/api/v1")
public class PlanSprintController extends BaseController {

    private final RequirementPlanService planService;
    private final SprintService sprintService;
    private final BacklogService backlogService;
    private final ExcelExportService excelExportService;

    public PlanSprintController(RequirementPlanService planService,
                                SprintService sprintService,
                                BacklogService backlogService,
                                ExcelExportService excelExportService) {
        this.planService = planService;
        this.sprintService = sprintService;
        this.backlogService = backlogService;
        this.excelExportService = excelExportService;
    }

    // ---------- 需求计划 ----------

    @GetMapping("/plans")
    public ApiResponse<List<Map<String, Object>>> plans() {
        return ApiResponse.ok(planService.list());
    }

    @GetMapping("/plans/{id}")
    public ApiResponse<Map<String, Object>> planDetail(@PathVariable Long id) {
        return ApiResponse.ok(planService.detail(id));
    }

    @PostMapping("/plans")
    @PreAuthorize("hasAuthority('menu:plans')")
    public ApiResponse<Object> createPlan(@RequestBody Map<String, Object> body) {
        RequirementPlan p = planService.create(
                (String) body.get("planCode"), (String) body.get("name"),
                ((Number) body.get("year")).intValue(),
                (String) body.get("description"), toLong(body.get("ownerId")));
        return ApiResponse.ok(planService.toVO(p));
    }

    @PutMapping("/plans/{id}")
    @PreAuthorize("hasAuthority('menu:plans')")
    public ApiResponse<Object> updatePlan(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        RequirementPlan p = planService.update(id, (String) body.get("name"),
                body.get("year") == null ? null : ((Number) body.get("year")).intValue(),
                (String) body.get("description"), toLong(body.get("ownerId")),
                (String) body.get("status"));
        return ApiResponse.ok(planService.toVO(p));
    }

    // ---------- 迭代 ----------

    @GetMapping("/sprints")
    public ApiResponse<List<Map<String, Object>>> sprints() {
        return ApiResponse.ok(sprintService.listAll());
    }

    @PostMapping("/sprints")
    @PreAuthorize("hasAuthority('sprint:create')")
    public ApiResponse<Object> createSprint(@RequestBody Map<String, String> body) {
        Sprint s = sprintService.create(body.get("code"), body.get("name"),
                parseDate(body.get("startDate")), parseDate(body.get("endDate")), body.get("status"));
        return ApiResponse.ok(s);
    }

    @PutMapping("/sprints/{id}")
    @PreAuthorize("hasAuthority('sprint:edit')")
    public ApiResponse<Object> updateSprint(@PathVariable Long id, @RequestBody Map<String, String> body) {
        return ApiResponse.ok(sprintService.update(id, body.get("name"),
                parseDate(body.get("startDate")), parseDate(body.get("endDate")), body.get("status")));
    }

    @DeleteMapping("/sprints/{id}")
    @PreAuthorize("hasAuthority('sprint:edit')")
    public ApiResponse<Void> deleteSprint(@PathVariable Long id) {
        sprintService.delete(id);
        return ApiResponse.ok();
    }

    /** 迭代故事清单（7 列 + storyId + currentStage）。 */
    @GetMapping("/sprints/{id}/stories")
    public ApiResponse<List<Map<String, Object>>> sprintStories(@PathVariable Long id) {
        return ApiResponse.ok(sprintService.listStories(id));
    }

    /** 从 Backlog 批量拉入迭代（事务内逐条留痕）。 */
    @PostMapping("/sprints/{id}/user-stories")
    @PreAuthorize("hasAuthority('story:sprint-assign')")
    public ApiResponse<Object> assignStories(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        List<String> failures = sprintService.assignStoriesFromBacklog(id,
                UserController.toLongList(body.get("storyIds")), currentUser());
        return ApiResponse.ok(Map.of("failures", failures));
    }

    /** 从迭代移除故事（回到 Backlog，留痕）。 */
    @DeleteMapping("/sprints/{id}/user-stories/{storyId}")
    @PreAuthorize("hasAuthority('story:sprint-assign')")
    public ApiResponse<Object> removeStory(@PathVariable Long id, @PathVariable Long storyId,
                                           @RequestParam(required = false) String reason) {
        return ApiResponse.ok(sprintService.removeStory(storyId, currentUser(), reason));
    }

    @GetMapping("/sprints/{id}/summary")
    public ApiResponse<Map<String, Object>> sprintSummary(@PathVariable Long id) {
        return ApiResponse.ok(sprintService.summary(id));
    }

    /** 会议卡点登记（计划会 PLANNING / 演示会 DEMO，仅 AC 清单快照）。 */
    @PostMapping("/sprints/{id}/meetings/{type}")
    public ApiResponse<Object> recordMeeting(@PathVariable Long id, @PathVariable String type,
                                             @RequestBody(required = false) Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> acSummary = body == null ? List.of()
                : (List<Map<String, Object>>) body.getOrDefault("acSummary", List.of());
        return ApiResponse.ok(sprintService.recordMeeting(id, MeetingType.valueOf(type.toUpperCase()),
                acSummary, currentUser()));
    }

    @GetMapping("/sprints/{id}/meetings")
    public ApiResponse<Object> meetings(@PathVariable Long id) {
        return ApiResponse.ok(sprintService.listMeetings(id));
    }

    /** 按迭代导出 Excel 清单（9 列）。 */
    @GetMapping("/sprints/{id}/export-excel")
    @PreAuthorize("hasAuthority('excel:export')")
    public ResponseEntity<byte[]> exportSprintExcel(@PathVariable Long id) {
        byte[] bytes = excelExportService.exportBySprint(id, currentUserId());
        Sprint sprint = sprintService.getOrThrow(id);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=" + sprint.getCode() + "-清单.xlsx")
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(bytes);
    }

    // ---------- 产品 Backlog ----------

    @GetMapping("/backlog")
    public ApiResponse<List<Map<String, Object>>> backlog(@RequestParam(required = false) String keyword) {
        return ApiResponse.ok(backlogService.list(keyword));
    }

    // ---------- Excel 按需求导出 + 导出历史 ----------

    @GetMapping("/requirements/{id}/export-excel")
    @PreAuthorize("hasAuthority('excel:export')")
    public ResponseEntity<byte[]> exportRequirementExcel(@PathVariable Long id,
                                                         @RequestParam(required = false) Long sprintId) {
        byte[] bytes = excelExportService.exportByRequirement(id, sprintId, currentUserId());
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=REQ-" + id + "-清单.xlsx")
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(bytes);
    }

    @GetMapping("/export-records")
    public ApiResponse<Object> exportRecords(@RequestParam String scopeType, @RequestParam Long scopeId) {
        return ApiResponse.ok(excelExportService.history(scopeType, scopeId));
    }

    private Long toLong(Object obj) {
        return obj == null ? null : ((Number) obj).longValue();
    }

    private LocalDate parseDate(String text) {
        return (text == null || text.isBlank()) ? null : LocalDate.parse(text);
    }
}
