package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.acceptance.AcDeclaration;
import com.bank.aird.entity.Feature;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.SourceEnum;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.AcService;
import com.bank.aird.service.FeatureService;
import com.bank.aird.service.SubmitTestService;
import com.bank.aird.service.UserStoryService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 特性 / 用户故事 / AC 控制器（在线增删改 + 牵头人 + 提测/UAT + AC 澄清与验收）。
 */
@RestController
@RequestMapping("/api/v1")
public class FeatureStoryController extends BaseController {

    private final FeatureService featureService;
    private final UserStoryService userStoryService;
    private final AcService acService;
    private final SubmitTestService submitTestService;
    private final RequirementRepository requirementRepository;
    private final com.bank.aird.service.SprintService sprintService;

    public FeatureStoryController(FeatureService featureService,
                                  UserStoryService userStoryService,
                                  AcService acService,
                                  SubmitTestService submitTestService,
                                  RequirementRepository requirementRepository,
                                  com.bank.aird.service.SprintService sprintService) {
        this.featureService = featureService;
        this.userStoryService = userStoryService;
        this.acService = acService;
        this.submitTestService = submitTestService;
        this.requirementRepository = requirementRepository;
        this.sprintService = sprintService;
    }

    // ---------- 特性 ----------

    @PostMapping("/features")
    @PreAuthorize("hasAuthority('feature:edit')")
    public ApiResponse<Object> createFeature(@RequestBody Map<String, Object> body) {
        Long requirementId = ((Number) body.get("requirementId")).longValue();
        String reqCode = requirementRepository.findById(requirementId).orElseThrow().getCode();
        Feature f = featureService.create(requirementId, reqCode,
                (String) body.get("name"), (String) body.get("description"), SourceEnum.MANUAL_EDITED);
        return ApiResponse.ok(featureService.toVO(f));
    }

    @PutMapping("/features/{id}")
    @PreAuthorize("hasAuthority('feature:edit')")
    public ApiResponse<Object> updateFeature(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        // containsKey 而不是「值是不是 null」：{"leaderId": null} 是「清空牵头人」的明确表态，
        // 不带这个键才是不表态。两者压成一路会让接口 200 而库里没变（30 号文 §6.3）。
        Feature f = featureService.update(id, (String) body.get("name"),
                (String) body.get("description"), toLong(body.get("leaderId")),
                body.containsKey("leaderId"));
        return ApiResponse.ok(featureService.toVO(f));
    }

    @DeleteMapping("/features/{id}")
    @PreAuthorize("hasAuthority('feature:edit')")
    public ApiResponse<Void> deleteFeature(@PathVariable Long id) {
        featureService.delete(id);
        return ApiResponse.ok();
    }

    // ---------- 用户故事 ----------

    @PostMapping("/user-stories")
    @PreAuthorize("hasAuthority('feature:edit')")
    public ApiResponse<Object> createStory(@RequestBody Map<String, Object> body) {
        Long requirementId = ((Number) body.get("requirementId")).longValue();
        String reqCode = requirementRepository.findById(requirementId).orElseThrow().getCode();
        UserStory s = userStoryService.create(requirementId, reqCode, toLong(body.get("featureId")),
                (String) body.get("title"), (String) body.get("description"), SourceEnum.MANUAL_EDITED);
        return ApiResponse.ok(userStoryService.toVO(s));
    }

    /** 编辑故事（故事点/任务模板 ID/牵头人/标题/描述/优先级/所属特性）。 */
    @PutMapping("/user-stories/{id}")
    @PreAuthorize("hasAuthority('feature:edit')")
    public ApiResponse<Object> updateStory(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        // 同上：leaderPresent 从报文里取，不在 service 层猜
        UserStory s = userStoryService.update(id,
                (String) body.get("title"), (String) body.get("description"),
                toInt(body.get("storyPoint")), toInt(body.get("taskTemplateId")),
                toInt(body.get("priority")), toLong(body.get("leaderId")),
                body.containsKey("leaderId"), toLong(body.get("featureId")));
        return ApiResponse.ok(userStoryService.toVO(s));
    }

    @DeleteMapping("/user-stories/{id}")
    @PreAuthorize("hasAuthority('feature:edit')")
    public ApiResponse<Void> deleteStory(@PathVariable Long id) {
        userStoryService.delete(id);
        return ApiResponse.ok();
    }

    /** 故事迁移迭代（留痕 StorySprintHistory）。 */
    @PutMapping("/user-stories/{id}/sprint")
    @PreAuthorize("hasAuthority('story:sprint-assign')")
    public ApiResponse<Object> moveStorySprint(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        UserStory s = sprintService.assignStory(id, ((Number) body.get("sprintId")).longValue(),
                currentUser(), (String) body.get("reason"));
        return ApiResponse.ok(userStoryService.toVO(s));
    }

    @GetMapping("/user-stories/{id}/sprint-history")
    public ApiResponse<Object> storySprintHistory(@PathVariable Long id) {
        return ApiResponse.ok(sprintService.storyHistory(id));
    }

    // ---------- 提测 / UAT（特性级 12/13 阶段） ----------

    @PostMapping("/features/{id}/submit-test")
    @PreAuthorize("hasAuthority('feature:submit-test')")
    public ApiResponse<Object> submitTest(@PathVariable Long id,
                                          @RequestBody(required = false) Map<String, String> body) {
        return ApiResponse.ok(submitTestService.submitTest(id, currentUser(),
                body == null ? null : body.get("remark")));
    }

    @PostMapping("/features/{id}/uat-complete")
    @PreAuthorize("hasAuthority('feature:uat-complete')")
    public ApiResponse<Object> uatComplete(@PathVariable Long id,
                                           @RequestBody(required = false) Map<String, String> body) {
        return ApiResponse.ok(submitTestService.uatComplete(id, currentUser(),
                body == null ? null : body.get("remark")));
    }

    // ---------- ⑫ 提测退回 / ⑬ UAT 退回（特性级 + 故事视角） ----------

    @PostMapping("/features/{id}/submit-test/reject")
    @PreAuthorize("hasAuthority('feature:submit-test-reject')")
    public ApiResponse<Object> rejectSubmitTest(@PathVariable Long id,
                                                @RequestBody(required = false) Map<String, Object> body) {
        return ApiResponse.ok(submitTestService.rejectSubmitTest(id, currentUser(),
                text(body, "reason"), text(body, "rejectTo"), storyIds(body)));
    }

    @PostMapping("/features/{id}/uat/reject")
    @PreAuthorize("hasAuthority('feature:uat-reject')")
    public ApiResponse<Object> rejectUat(@PathVariable Long id,
                                         @RequestBody(required = false) Map<String, Object> body) {
        return ApiResponse.ok(submitTestService.rejectUat(id, currentUser(),
                text(body, "reason"), text(body, "rejectTo"), storyIds(body)));
    }

    @PostMapping("/stories/{id}/submit-test/reject")
    @PreAuthorize("hasAuthority('feature:submit-test-reject')")
    public ApiResponse<Object> rejectSubmitTestByStory(@PathVariable Long id,
                                                       @RequestBody(required = false) Map<String, Object> body) {
        return ApiResponse.ok(submitTestService.rejectSubmitTestByStory(id, currentUser(),
                text(body, "reason"), text(body, "rejectTo"), storyIds(body)));
    }

    @PostMapping("/stories/{id}/uat/reject")
    @PreAuthorize("hasAuthority('feature:uat-reject')")
    public ApiResponse<Object> rejectUatByStory(@PathVariable Long id,
                                                @RequestBody(required = false) Map<String, Object> body) {
        return ApiResponse.ok(submitTestService.rejectUatByStory(id, currentUser(),
                text(body, "reason"), text(body, "rejectTo"), storyIds(body)));
    }

    private String text(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private java.util.List<Long> storyIds(Map<String, Object> body) {
        Object raw = body == null ? null : body.get("storyIds");
        if (!(raw instanceof java.util.List<?> list)) {
            return java.util.List.of();
        }
        java.util.List<Long> ids = new java.util.ArrayList<>();
        for (Object item : list) {
            if (item instanceof Number number) {
                ids.add(number.longValue());
            } else if (item != null) {
                try {
                    ids.add(Long.parseLong(String.valueOf(item).trim()));
                } catch (NumberFormatException ex) {
                    throw new com.bank.aird.common.BusinessException(400, "storyIds 含非法值: " + item);
                }
            }
        }
        return ids;
    }

    // ---------- AC ----------

    @GetMapping("/user-stories/{id}/acs")
    public ApiResponse<Object> listAcs(@PathVariable Long id) {
        // 关闭态 = 改造前那 12 个键；开启态 = 12 + acceptanceState/basisCount/pendingReason
        return ApiResponse.ok(acService.toVOs(acService.listByStory(id)));
    }

    /**
     * 单条 AC 的依据明细（抽屉里展示依据行、选依据时用）。<b>关闭态 404</b>。
     */
    @GetMapping("/acs/{id}/bases")
    public ApiResponse<Object> listBases(@PathVariable Long id,
                                         @RequestParam(name = "includeVoided", required = false,
                                                 defaultValue = "false") boolean includeVoided) {
        return ApiResponse.ok(acService.listBases(id, includeVoided));
    }

    /** AC 澄清确认（计划会，需求详情内）。 */
    @PutMapping("/acs/{id}/clarify")
    @PreAuthorize("hasAuthority('ac:clarify')")
    public ApiResponse<Object> clarify(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        boolean clarified = !Boolean.FALSE.equals(body.get("clarified"));
        return ApiResponse.ok(acService.toVO(acService.clarify(id, clarified, currentUserId())));
    }

    /** AC 内容编辑（计划会澄清修改）。 */
    @PutMapping("/acs/{id}")
    @PreAuthorize("hasAuthority('ac:clarify')")
    public ApiResponse<Object> updateAc(@PathVariable Long id, @RequestBody Map<String, String> body) {
        return ApiResponse.ok(acService.toVO(acService.updateContent(id, body.get("content"))));
    }

    /**
     * AC 验收确认（演示会，迭代故事清单内；独立记录，不改澄清态）。
     *
     * <p>body 承载"表态"：{@code {"basis":[...]}} 或 {@code {"exempt":{"reason":"..."}}}；
     * 门禁关闭时两者都不许带（空 body 合法，兼容既有调用）。见设计 §4.3。</p>
     */
    @PutMapping("/acs/{id}/accept")
    @PreAuthorize("hasAuthority('ac:accept')")
    public ApiResponse<Object> accept(@PathVariable Long id,
                                      @RequestBody(required = false) AcDeclaration body) {
        return ApiResponse.ok(acService.toVO(acService.accept(id, currentUserId(), body)));
    }

    /**
     * 补挂验收依据（只追加，写当前轮；不允许改既有行——本接口没有 basisId 入参）。见设计 §4.4。
     *
     * <p>路径用复数 {@code /bases}，与 {@code GET /acs/{id}/bases} 一致：同一个资源不该有两种拼法，
     * 而"一堆依据"本来就是复数语义。</p>
     */
    @PutMapping("/acs/{id}/bases")
    @PreAuthorize("hasAuthority('ac:accept')")
    public ApiResponse<Object> appendBasis(@PathVariable Long id,
                                           @RequestBody(required = false) AcDeclaration body) {
        if (body == null || body.basis() == null) {
            throw com.bank.aird.common.BusinessException.badRequest("请提供 basis[]");
        }
        return ApiResponse.ok(acService.toVO(
                acService.appendBasis(id, currentUserId(), body.basis())));
    }

    /** 取消验收确认（只作废该轮依据，行数不减）。 */
    @PutMapping("/acs/{id}/unaccept")
    @PreAuthorize("hasAuthority('ac:accept')")
    public ApiResponse<Object> unaccept(@PathVariable Long id) {
        return ApiResponse.ok(acService.toVO(acService.unaccept(id, currentUserId())));
    }

    private Long toLong(Object obj) {
        return obj == null ? null : ((Number) obj).longValue();
    }

    private Integer toInt(Object obj) {
        return obj == null ? null : ((Number) obj).intValue();
    }
}
