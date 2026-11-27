package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.report.TestReportVO;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.ReviewRecord;
import com.bank.aird.entity.SpecDocument;
import com.bank.aird.entity.User;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.StageBlockRecordRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.*;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 需求域控制器：上传/更新说明书/列表/详情/8 阶段节点/4 卡点确认/打回/阻断处置/
 * 评审与需规产物/测试报告/文件级结果。
 */
@RestController
@RequestMapping("/api/v1/requirements")
public class RequirementController extends BaseController {

    private final RequirementService requirementService;
    private final StageConfirmService stageConfirmService;
    private final BlockHandlerService blockHandlerService;
    private final ReviewService reviewService;
    private final SpecDocService specDocService;
    private final DocxExportService docxExportService;
    private final PipelineService pipelineService;
    private final ArtifactResultService artifactResultService;
    private final FeatureService featureService;
    private final UserStoryService userStoryService;
    /** 连续打回上限（与 app.stage-reject.max-rounds 一致，供前端置灰 REGENERATE 使用）。 */
    @org.springframework.beans.factory.annotation.Value("${app.stage-reject.max-rounds:3}")
    private int stageRejectMaxRounds = 3;

    private final RbacService rbacService;
    private final StageBlockRecordRepository blockRecordRepository;
    private final UserStoryRepository userStoryRepository;
    private final StageRejectService stageRejectService;
    private final StageApprovalQueryService stageApprovalQueryService;
    private final GenerationStatusService generationStatusService;
    private final FeatureVersionService featureVersionService;
    /** ⑥⑦ 外部测试报告接收（v3.1：平台不执行测试，只接收 jacoco/surefire 原始文件）。 */
    private final com.bank.aird.service.report.TestReportIngestService testReportIngestService;
    /** 报告上传的横向归属闸（谁能往哪个需求塞证据）。控制器只调它，不在这里堆 if。 */
    private final com.bank.aird.service.report.RequirementIngestAccessGuard ingestAccessGuard;
    /** V45：验收核验汇总（只读）。 */
    private final com.bank.aird.service.acceptance.AcceptanceQueryService acceptanceQueryService;
    /** V45：门禁开关（关闭态 /acceptance-summary 返回 404 的唯一依据）。 */
    private final com.bank.aird.config.AcceptanceConfig acceptanceConfig;

    public RequirementController(RequirementService requirementService,
                                 StageConfirmService stageConfirmService,
                                 BlockHandlerService blockHandlerService,
                                 ReviewService reviewService,
                                 SpecDocService specDocService,
                                 DocxExportService docxExportService,
                                 PipelineService pipelineService,
                                 ArtifactResultService artifactResultService,
                                 FeatureService featureService,
                                 UserStoryService userStoryService,
                                 RbacService rbacService,
                                 StageBlockRecordRepository blockRecordRepository,
                                 UserStoryRepository userStoryRepository,
                                 StageRejectService stageRejectService,
                                 StageApprovalQueryService stageApprovalQueryService,
                                 GenerationStatusService generationStatusService,
                                 FeatureVersionService featureVersionService,
                                 com.bank.aird.service.report.TestReportIngestService testReportIngestService,
                                 com.bank.aird.service.report.RequirementIngestAccessGuard ingestAccessGuard,
                                 com.bank.aird.service.acceptance.AcceptanceQueryService acceptanceQueryService,
                                 com.bank.aird.config.AcceptanceConfig acceptanceConfig) {
        this.acceptanceQueryService = acceptanceQueryService;
        this.acceptanceConfig = acceptanceConfig;
        this.requirementService = requirementService;
        this.stageConfirmService = stageConfirmService;
        this.blockHandlerService = blockHandlerService;
        this.reviewService = reviewService;
        this.specDocService = specDocService;
        this.docxExportService = docxExportService;
        this.pipelineService = pipelineService;
        this.artifactResultService = artifactResultService;
        this.featureService = featureService;
        this.userStoryService = userStoryService;
        this.rbacService = rbacService;
        this.blockRecordRepository = blockRecordRepository;
        this.userStoryRepository = userStoryRepository;
        this.stageRejectService = stageRejectService;
        this.stageApprovalQueryService = stageApprovalQueryService;
        this.generationStatusService = generationStatusService;
        this.featureVersionService = featureVersionService;
        this.testReportIngestService = testReportIngestService;
        this.ingestAccessGuard = ingestAccessGuard;
    }

    // ---------- 上传 / 列表 / 详情 ----------

    /** 上传需求（新建，multipart）。 */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('req:upload')")
    public ApiResponse<Object> upload(@RequestParam Long planId,
                                      @RequestParam(required = false) String title,
                                      @RequestParam("file") MultipartFile file) throws IOException {
        Requirement req = requirementService.upload(planId, title, file, currentUser());
        return ApiResponse.ok(requirementService.toListVO(req));
    }

    /** 更新说明书（覆盖，不留版本历史）。 */
    @PostMapping(value = "/{id}/document", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('req:update-doc')")
    public ApiResponse<Object> updateDocument(@PathVariable Long id,
                                              @RequestParam("file") MultipartFile file) throws IOException {
        Requirement req = requirementService.updateDocument(id, file, currentUser());
        return ApiResponse.ok(requirementService.toListVO(req));
    }

    /** 需求列表（在办/已归档标签页）。 */
    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(@RequestParam(defaultValue = "false") boolean archived) {
        return ApiResponse.ok(requirementService.list(archived));
    }

    /**
     * 需求管理页 Tab 计数（在办 / 已归档）。
     *
     * <p>与 {@link #list(boolean)} 同口径（同一 `archived` 条件、同样匿名可读、无额外权限点），
     * 但走独立 COUNT 查询：Tab 上的数字与「当前激活哪个 Tab」彻底解耦，也不再依赖列表是否加载完成。</p>
     */
    @GetMapping("/counts")
    public ApiResponse<Map<String, Object>> counts() {
        return ApiResponse.ok(requirementService.counts());
    }

    @GetMapping("/milestone-warnings")
    public ApiResponse<List<Map<String, Object>>> milestoneWarnings() {
        return ApiResponse.ok(requirementService.milestoneWarnings());
    }

    /**
     * 全局搜索（v1.1 TopBar）：编号/标题模糊、大小写不敏感，返回轻量列表。
     *
     * <p>{@code keyword} trim 后为空 → 空数组；{@code limit} 1..20、默认 8；
     * 结果按 {@code updatedAt DESC}；登录即可（与需求列表一致，无新增权限点）。</p>
     */
    @GetMapping("/search")
    public ApiResponse<List<Map<String, Object>>> search(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "8") int limit) {
        return ApiResponse.ok(requirementService.search(keyword, limit));
    }

    /** 需求详情（瞬时状态视图 + 8 阶段节点）。 */
    @GetMapping("/{id}/detail")
    public ApiResponse<Map<String, Object>> detail(@PathVariable Long id) {
        return ApiResponse.ok(requirementService.detail(id, currentUserId()));
    }

    /**
     * 验收核验汇总（{@code GET /requirements/{id}/acceptance-summary}）。设计 §4.2。
     *
     * <p><b>关闭态返回 404</b>，与 {@code /insights/summary} 同口径：语义是"这套数据在本部署里不存在"，
     * 不是"查不到"。因此它**不能**与"需求不存在"共用同一句文案——排障时要能分清是配置没开还是 id 错了。</p>
     *
     * <p><b>只读</b>：本端点不写任何数据，仅供需求详情「验收核验」区与 ⑧ 预检使用。</p>
     */
    @GetMapping("/{id}/acceptance-summary")
    public ApiResponse<Object> acceptanceSummary(@PathVariable Long id) {
        if (!acceptanceConfig.isGateEnabled()) {
            throw com.bank.aird.common.BusinessException.notFound(
                    "验收核验未启用（app.acceptance.gate.enabled=false），本接口不提供数据");
        }
        return ApiResponse.ok(acceptanceQueryService.summary(id));
    }

    /** 8 阶段节点（含 canConfirm / 卡点标记 / 通过人时间 / BLOCKED 态）。 */
    @GetMapping("/{id}/stages")
    public ApiResponse<List<Map<String, Object>>> stages(@PathVariable Long id) {
        return ApiResponse.ok(requirementService.stages(id, currentUserId()));
    }

    /** 里程碑设定。 */
    @PutMapping("/{id}/milestones")
    @PreAuthorize("hasAuthority('req:milestone')")
    public ApiResponse<Object> updateMilestones(@PathVariable Long id, @RequestBody Map<String, String> body) {
        Requirement req = requirementService.updateMilestones(id,
                parseDate(body.get("planDevDate")), parseDate(body.get("planTestDate")),
                parseDate(body.get("planReleaseDate")));
        return ApiResponse.ok(requirementService.toListVO(req));
    }

    /** 归档/取消归档。 */
    @PutMapping("/{id}/archive")
    @PreAuthorize("hasAuthority('req:archive')")
    public ApiResponse<Object> archive(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Requirement req = requirementService.setArchived(id, Boolean.TRUE.equals(body.get("archived")));
        return ApiResponse.ok(requirementService.toListVO(req));
    }

    private LocalDate parseDate(String text) {
        return (text == null || text.isBlank()) ? null : LocalDate.parse(text);
    }

    // ---------- 4 个人工确认卡点 ----------

    /**
     * 统一确认放行：{stage} ∈ REQ_REVIEW / SPEC_REVIEW / FEATURE_STORY / TEST_REPORT。
     *
     * <p><b>v1.2</b>：请求体可选 {@code humanReviewed}（默认 {@code false}）。当该阶段 AI 产物被判定
     * 「需人工确认」（L4/L5 解析降级）时，必须传 {@code true} 才能确认，否则 409 —— 校验发生在
     * 状态机 transition 之前，失败时状态不变。</p>
     */
    @PostMapping("/{id}/stages/{stage}/confirm")
    public ApiResponse<Object> confirm(@PathVariable Long id, @PathVariable String stage,
                                       @RequestBody(required = false) Map<String, Object> body) {
        User operator = currentUser();
        checkConfirmPermission(stage, operator);
        String comment = body == null || body.get("comment") == null
                ? null : String.valueOf(body.get("comment"));
        boolean humanReviewed = body != null && Boolean.TRUE.equals(body.get("humanReviewed"));
        Requirement req = stageConfirmService.confirm(id, stage, operator, comment, humanReviewed);
        return ApiResponse.ok(requirementService.detail(req.getId(), operator.getId()));
    }

    /** 打回（去向 + 原因）：按阶段落 rejectTarget，异步/内联重生成，返回第几次打回与生成任务。 */
    @PostMapping("/{id}/stages/{stage}/reject")
    public ApiResponse<Object> reject(@PathVariable Long id, @PathVariable String stage,
                                      @RequestBody(required = false) Map<String, Object> body) {
        User operator = currentUser();
        checkConfirmPermission(stage, operator);
        String reason = body == null || body.get("reason") == null ? null : String.valueOf(body.get("reason"));
        String rejectTargetText = body == null || body.get("rejectTarget") == null
                ? null : String.valueOf(body.get("rejectTarget"));
        String targetStage = body == null || body.get("targetStage") == null
                ? null : String.valueOf(body.get("targetStage"));
        List<Long> retestStoryIds = parseStoryIds(body == null ? null : body.get("retestStoryIds"));
        com.bank.aird.enums.RejectTarget rejectTarget;
        try {
            rejectTarget = com.bank.aird.enums.RejectTarget.parseOrNull(rejectTargetText);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(400, "非法打回去向: " + rejectTargetText);
        }
        StageRejectService.RejectResult result = stageRejectService.rejectDetailed(
                id, stage, operator, reason, rejectTarget, targetStage, retestStoryIds);
        Map<String, Object> vo = new java.util.LinkedHashMap<>();
        vo.put("requirementId", result.requirement().getId());
        vo.put("status", result.requirement().getStatus());
        vo.put("statusLabel", result.statusLabel());
        vo.put("rejectRecordId", result.record().getId());
        vo.put("rejectSeq", result.rejectSeq());
        vo.put("escalationLevel", result.escalationLevel());
        vo.put("rejectTarget", result.record().getRejectTarget());
        vo.put("targetStage", result.record().getTargetStage());
        vo.put("generationTaskId", result.task() == null ? null : result.task().getId());
        vo.put("generationState", result.task() == null ? null : result.task().getState());
        vo.put("submitterNotifiedRoles", result.redoOwnerRoles());
        vo.put("maxRoundsReached", result.rejectSeq() >= resolveMaxRounds());
        return ApiResponse.ok(vo);
    }

    /** 连续打回上限（与 app.stage-reject.max-rounds 一致）。 */
    private int resolveMaxRounds() {
        return stageRejectMaxRounds;
    }

    private List<Long> parseStoryIds(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<Long> ids = new java.util.ArrayList<>();
        for (Object item : list) {
            if (item instanceof Number number) {
                ids.add(number.longValue());
            } else if (item != null) {
                try {
                    ids.add(Long.parseLong(String.valueOf(item).trim()));
                } catch (NumberFormatException ex) {
                    throw new BusinessException(400, "retestStoryIds 含非法值: " + item);
                }
            }
        }
        return ids;
    }

    /** RBAC 按钮级权限点校验（StageRolePolicy 角色在 Service 双重校验）。 */
    private void checkConfirmPermission(String stage, User operator) {
        MergedStageEnum stageEnum = switch (stage) {
            case "REQ_REVIEW" -> MergedStageEnum.REQUIREMENT_REVIEW;
            case "SPEC_REVIEW" -> MergedStageEnum.SPEC_REVIEW;
            case "FEATURE_STORY" -> MergedStageEnum.FEATURE_STORY;
            case "TEST_REPORT" -> MergedStageEnum.TEST_REPORT;
            default -> throw new BusinessException(400, "非法确认阶段: " + stage);
        };
        if (!rbacService.hasPermission(operator.getId(), stageEnum.getConfirmPermission())) {
            throw BusinessException.forbidden("缺少权限点：" + stageEnum.getConfirmPermission());
        }
    }

    /** ① 打回后补充材料重新提交。 */
    @PostMapping("/{id}/resubmit")
    public ApiResponse<Object> resubmit(@PathVariable Long id) {
        Requirement req = stageConfirmService.resubmit(id, currentUser());
        return ApiResponse.ok(requirementService.toListVO(req));
    }

    // ---------- 阻断处置 ----------

    /** 阻断记录（含处置留痕）。 */
    @GetMapping("/{id}/blocks")
    public ApiResponse<Object> blocks(@PathVariable Long id) {
        return ApiResponse.ok(blockRecordRepository.findByRequirementIdOrderByCreatedAtDesc(id));
    }

    /** 阻断处置：POST /{id}/block/{action}（FORCE_PASS 必填 reason）。 */
    @PostMapping("/{id}/block/{action}")
    public ApiResponse<Object> handleBlock(@PathVariable Long id, @PathVariable String action,
                                           @RequestBody(required = false) Map<String, String> body) {
        User operator = currentUser();
        String reason = body == null ? null : body.get("reason");
        Requirement req = blockHandlerService.handle(id, action, operator, reason);
        return ApiResponse.ok(requirementService.detail(req.getId(), operator.getId()));
    }

    // ---------- ① 需求评审产物 ----------

    @GetMapping("/{id}/review")
    public ApiResponse<Map<String, Object>> review(@PathVariable Long id) {
        ReviewRecord record = reviewService.latestOf(id);
        return ApiResponse.ok(reviewService.toVO(record));
    }

    /** 保存人工评审富文本。 */
    @PutMapping("/{id}/review/content")
    public ApiResponse<Object> saveReviewContent(@PathVariable Long id, @RequestBody Map<String, String> body) {
        ReviewRecord record = reviewService.saveRichContent(id, body.get("html"), currentUserId());
        return ApiResponse.ok(reviewService.toVO(record));
    }

    /** 导出评审文档（HTML）。 */
    @GetMapping("/{id}/review/export")
    @PreAuthorize("hasAuthority('review:export')")
    public ResponseEntity<String> exportReview(@PathVariable Long id) {
        Requirement req = requirementService.getOrThrow(id);
        String html = reviewService.exportReviewHtml(req);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=review-" + req.getCode() + ".html")
                .contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
                .body(html);
    }

    // ---------- ③ 需规产物 ----------

    @GetMapping("/{id}/spec")
    public ApiResponse<Map<String, Object>> spec(@PathVariable Long id) {
        SpecDocument doc = specDocService.latestOf(id);
        return ApiResponse.ok(specDocService.toVO(doc));
    }

    /**
     * ③ 需规预评审（v1.2 新增）：AI 出预评审意见，<b>人工保留最终拍板权</b>。
     *
     * <p>回答产品口径里"③ 的 Skill 现在是占位 prompt"那条：接通真实 AI 后，
     * ③ 由「人工自己看」变成「AI 先给预评审意见，人再拍板」，11 阶段口径才自洽。</p>
     *
     * <p><b>只读</b>：不推进状态机、不改需规内容。评审结论由人看完后走既有 confirm 接口。</p>
     */
    @PostMapping("/{id}/spec/pre-review")
    public ApiResponse<Object> specPreReview(@PathVariable Long id) {
        SpecDocument doc = specDocService.latestOf(id);
        return ApiResponse.ok(specDocService.preReview(id, doc));
    }

    /**
     * 需规在线编辑保存。
     *
     * <p>可选入参 `version`（乐观锁，缺陷 P1-1）：携带时与库中最新版比对，不一致返回 409，
     * 避免 AI 重新生成出 v2 后前端仍用 v1 正文**静默覆盖**；不携带时保持改造前行为。</p>
     */
    @PutMapping("/{id}/spec")
    public ApiResponse<Object> saveSpec(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Object rawHtml = body == null ? null : body.get("html");
        SpecDocument doc = specDocService.saveContent(id,
                rawHtml == null ? null : String.valueOf(rawHtml),
                currentUserId(),
                parseVersion(body == null ? null : body.get("version")));
        return ApiResponse.ok(specDocService.toVO(doc));
    }

    /**
     * 解析可选的版本号：JSON 数字或数字字符串均接受；缺省/非法/非正数一律视为「未传」（不校验）。
     */
    private Integer parseVersion(Object raw) {
        if (raw == null) {
            return null;
        }
        try {
            int version = raw instanceof Number number
                    ? number.intValue() : Integer.parseInt(String.valueOf(raw).trim());
            return version > 0 ? version : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** 需规导出（有模板→docx 占位符填充；无模板→Markdown）。 */
    @GetMapping("/{id}/spec/export")
    @PreAuthorize("hasAuthority('spec:export')")
    public ResponseEntity<byte[]> exportSpec(@PathVariable Long id) {
        Requirement req = requirementService.getOrThrow(id);
        SpecDocument doc = specDocService.latestOf(id);
        if ("docx".equals(specDocService.exportDecision(id))) {
            byte[] bytes = docxExportService.exportSpecDocx(req, doc);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=spec-" + req.getCode() + ".docx")
                    .contentType(MediaType.parseMediaType(
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                    .body(bytes);
        }
        byte[] bytes = (doc.getContentMarkdown() == null ? "" : doc.getContentMarkdown())
                .getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=spec-" + req.getCode() + ".md")
                .contentType(MediaType.parseMediaType("text/markdown;charset=UTF-8"))
                .body(bytes);
    }

    // ---------- ⑧ 测试报告 ----------

    @GetMapping("/{id}/test-report")
    public ApiResponse<TestReportVO> testReport(@PathVariable Long id) {
        // 叠加式变更：markdown 保留，新增 version/generatedAt/generationTaskId/revisionNote
        return ApiResponse.ok(pipelineService.testReportDetail(id));
    }

    // ---------- ⑥⑦ 外部测试报告接收 ----------

    /**
     * 上传 jacoco/surefire 原始报告，由平台解析后作为 ⑥⑦ 门禁的读数来源。
     *
     * <p><b>为什么是 multipart 直传而不是「接口推送 JSON」</b>：客户选定的形态是「人工上传原始文件」。
     * 让上传人先把 jacoco 数字抄成 JSON，等于在平台外面多一道人工转换——那一层抄错不会有人发现，
     * 而原件就在手里。所以这里收原件，解析放在平台内。</p>
     *
     * <p>权限 {@code report:ingest}：上传只是<b>提交证据</b>，与 ⑧ 的 {@code report:confirm}
     * （QA 确认结论成立）责任不同，故拆成两个权限点。V18 已把开发人员从 {@code report:confirm}
     * 上摘掉，若复用该点，产出报告的人将无法自己回传，只能找 QA 代传。授权见迁移 V32：
     * 平台管理员 / 开发人员 / QA，需求管理员与业务不授。</p>
     *
     * <p><b>为什么 {@code files} 是 {@code required = false}</b>：这个端口收的是「人手动传的证据」，
     * 漏附件是最常见的误操作。若交给框架判定必填，缺 part 会在方法进入之前抛
     * {@code MissingServletRequestPartException}，落到兜底处理器变成 500「系统内部错误」——
     * 用户看不懂，这次尝试也不会留下任何痕迹。改为可选后由 {@code TestReportIngestService.validateFiles}
     * 统一拒收（业务 400「未上传任何文件」），并照常写审计。目标是：让人看清原因，也让这次失败可追溯。</p>
     */
    @PostMapping(value = "/{id}/reports/ingest", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('report:ingest')")
    public ApiResponse<com.bank.aird.dto.report.TestReportIngestVO> ingestReport(
            @PathVariable Long id,
            @RequestParam String stage,
            @RequestParam(required = false) String commitSha,
            @RequestParam(value = "files", required = false) MultipartFile[] files) throws IOException {
        MergedStageEnum stageEnum;
        try {
            stageEnum = MergedStageEnum.valueOf(stage);
        } catch (IllegalArgumentException e) {
            throw BusinessException.badRequest("未知阶段：" + stage);
        }
        List<com.bank.aird.service.report.TestReportIngestService.UploadedFile> uploaded = new java.util.ArrayList<>();
        if (files != null) {
            for (MultipartFile f : files) {
                uploaded.add(new com.bank.aird.service.report.TestReportIngestService.UploadedFile(
                        f.getOriginalFilename(), f.getBytes()));
            }
        }
        var actor = currentUser();
        // 横向归属闸：权限点 report:ingest 只回答「你干不干这类活」，还要回答「这件事归不归你」。
        // 少这一道，任何有上传权的人都能往别人的需求里塞证据，而报告正是 ⑥⑦ 的放行依据。
        // 判定规则与拒绝留痕都在 guard 里（单一入口），控制器不做 if。
        ingestAccessGuard.assertCanIngest(id, actor, stageEnum);
        var row = testReportIngestService.ingest(id,
                new com.bank.aird.service.report.TestReportIngestService.Command(
                        stageEnum, commitSha, actor.getId(), actor.getName()),
                uploaded);
        return ApiResponse.ok(com.bank.aird.dto.report.TestReportIngestVO.of(row));
    }

    /** 某需求的报告接收流水（新的在前）：收了哪几次、每次归属对不对，都可查。 */
    @GetMapping("/{id}/reports")
    public ApiResponse<List<com.bank.aird.dto.report.TestReportIngestVO>> reportIngests(@PathVariable Long id) {
        return ApiResponse.ok(testReportIngestService.history(id).stream()
                .map(com.bank.aird.dto.report.TestReportIngestVO::of)
                .toList());
    }

    // ---------- ⑤⑥⑦ 文件级结果 ----------

    @GetMapping("/{id}/artifact-results")
    public ApiResponse<Object> artifactResults(@PathVariable Long id, @RequestParam String stage) {
        MergedStageEnum stageEnum = MergedStageEnum.valueOf(stage);
        return ApiResponse.ok(Map.of(
                "groups", artifactResultService.groupByStory(id, stageEnum),
                "summary", artifactResultService.summary(id, stageEnum)));
    }

    // ---------- 清单（瞬时状态视图，支持版本切换） ----------

    /**
     * 特性清单。
     *
     * @param version {@code latest}（缺省）= 当前版（active=true，等价于改造前行为）；{@code N} = 第 N 版（含历史）
     */
    @GetMapping("/{id}/features")
    public ApiResponse<Object> features(@PathVariable Long id,
                                        @RequestParam(required = false) String version) {
        if (version == null || version.isBlank() || "latest".equalsIgnoreCase(version)) {
            return ApiResponse.ok(featureService.listByRequirement(id).stream()
                    .map(featureService::toVO).toList());
        }
        int parsed = parseVersion(version);
        return ApiResponse.ok(featureVersionService.listFeaturesOfVersion(id, parsed).stream()
                .map(featureService::toVO).toList());
    }

    /**
     * 用户故事清单。
     *
     * @param version   {@code latest}（缺省）= 当前版；{@code N} = 第 N 版（含历史）
     * @param featureId 与 {@code version} 互斥，优先 {@code featureId}（按特性看当前版）
     */
    @GetMapping("/{id}/user-stories")
    public ApiResponse<Object> userStories(@PathVariable Long id,
                                           @RequestParam(required = false) Long featureId,
                                           @RequestParam(required = false) String version) {
        if (featureId != null) {
            return ApiResponse.ok(userStoryRepository.findByFeatureId(featureId).stream()
                    .map(userStoryService::toVO).toList());
        }
        if (version == null || version.isBlank() || "latest".equalsIgnoreCase(version)) {
            return ApiResponse.ok(userStoryRepository.findByRequirementId(id).stream()
                    .map(userStoryService::toVO).toList());
        }
        int parsed = parseVersion(version);
        return ApiResponse.ok(featureVersionService.listStoriesOfVersion(id, parsed).stream()
                .map(userStoryService::toVO).toList());
    }

    // ---------- 打回记录 / 生成状态 / 版本（P0-2 读侧） ----------

    /** 操作记录时间线（打回 + 确认 + 回滚混排，operate_time desc）。 */
    @GetMapping("/{id}/stage-approvals")
    public ApiResponse<Object> stageApprovals(@PathVariable Long id,
                                              @RequestParam(required = false) String stage,
                                              @RequestParam(required = false) String action,
                                              @RequestParam(required = false) Integer limit) {
        return ApiResponse.ok(stageApprovalQueryService.list(id, stage, action, limit));
    }

    /** 生成状态（前端按 pollAfterMs 轮询）。 */
    @GetMapping("/{id}/generation-status")
    public ApiResponse<Object> generationStatus(@PathVariable Long id,
                                                @RequestParam(required = false) String stage) {
        return ApiResponse.ok(generationStatusService.statusOf(id, stage));
    }

    /** 生成失败重试（生成新任务，不复用旧任务）。 */
    @PostMapping("/{id}/generation-status/retry")
    public ApiResponse<Object> retryGeneration(@PathVariable Long id,
                                               @RequestBody(required = false) Map<String, Object> body) {
        Object raw = body == null ? null : body.get("taskId");
        if (!(raw instanceof Number number)) {
            throw new BusinessException(400, "缺少 taskId");
        }
        return ApiResponse.ok(generationStatusService.retry(id, number.longValue(), currentUser()));
    }

    /** ④ 版本清单（当前版 + 历史版）。 */
    @GetMapping("/{id}/feature-versions")
    public ApiResponse<Object> featureVersions(@PathVariable Long id) {
        return ApiResponse.ok(featureVersionService.listVersions(id));
    }

    /** ④ 版本回滚（目标版 active=true，其余 active=false，不删除任何数据）。 */
    @PostMapping("/{id}/feature-versions/{version}/rollback")
    @PreAuthorize("hasAuthority('feature:version-rollback')")
    public ApiResponse<Object> rollbackFeatureVersion(@PathVariable Long id, @PathVariable int version,
                                                      @RequestBody(required = false) Map<String, String> body) {
        String reason = body == null ? null : body.get("reason");
        int activeVersion = featureVersionService.rollback(id, version, currentUser(), reason);
        Map<String, Object> vo = new java.util.LinkedHashMap<>();
        vo.put("requirementId", id);
        vo.put("activeVersion", activeVersion);
        vo.put("versions", featureVersionService.listVersions(id));
        return ApiResponse.ok(vo);
    }

    private int parseVersion(String version) {
        try {
            int parsed = Integer.parseInt(version.trim());
            if (parsed < 1) {
                throw new NumberFormatException("version < 1");
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new BusinessException(400, "非法版本号: " + version + "（合法：latest 或 >=1 的整数）");
        }
    }
}
