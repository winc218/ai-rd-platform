package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.entity.Skill;
import com.bank.aird.service.SkillService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Skill 管理控制器（按 11 阶段分组 + 唯一默认 + 增删改 + 拖拽改绑定阶段；仅平台管理员）。
 */
@RestController
@RequestMapping("/api/v1/skills")
public class SkillController extends BaseController {

    private final SkillService skillService;

    public SkillController(SkillService skillService) {
        this.skillService = skillService;
    }

    /** 按 11 阶段分组返回（每组唯一默认标记）。 */
    @GetMapping
    @PreAuthorize("hasAuthority('skill:manage')")
    public ApiResponse<List<Map<String, Object>>> list() {
        return ApiResponse.ok(skillService.listGroupByStage());
    }

    /** 上传 Markdown 技能包（SKILL.md：YAML front-matter + Prompt 模板）。 */
    @PostMapping(consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('skill:create')")
    public ApiResponse<Object> upload(@RequestParam String skillCode,
                                      @RequestParam(required = false) String stage,
                                      @RequestParam("file") MultipartFile file) throws IOException {
        String markdown = new String(file.getBytes(), StandardCharsets.UTF_8);
        Skill skill = skillService.upload(skillCode, markdown, stage, currentUser().getName());
        return ApiResponse.ok(skillService.toVO(skill));
    }

    /** 修改 Skill 元数据。 */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('skill:update')")
    public ApiResponse<Object> update(@PathVariable Long id, @RequestBody Map<String, String> body) {
        return ApiResponse.ok(skillService.toVO(
                skillService.updateMeta(id, body.get("name"), body.get("description"), body.get("owner"))));
    }

    /** 修改绑定阶段（表单下拉 / 拖拽）。 */
    @PutMapping("/{id}/stage")
    @PreAuthorize("hasAuthority('skill:bind-stage')")
    public ApiResponse<Object> rebindStage(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(skillService.toVO(skillService.rebindStage(id,
                (String) body.get("targetStage"),
                Boolean.TRUE.equals(body.get("makeDefault")),
                currentUserId(), currentUser().getName())));
    }

    /** 同阶段内拖拽排序。 */
    @PutMapping("/stage/reorder")
    @PreAuthorize("hasAuthority('skill:bind-stage')")
    public ApiResponse<Void> reorder(@RequestBody Map<String, Object> body) {
        skillService.reorder((String) body.get("stage"),
                UserController.toLongList(body.get("orderedSkillIds")));
        return ApiResponse.ok();
    }

    /** 设为默认（同阶段唯一）。 */
    @PutMapping("/{id}/default")
    @PreAuthorize("hasAuthority('skill:set-default')")
    public ApiResponse<Object> setDefault(@PathVariable Long id) {
        return ApiResponse.ok(skillService.toVO(
                skillService.setDefault(id, currentUserId(), currentUser().getName())));
    }

    /** 启停。 */
    @PutMapping("/{id}/status")
    @PreAuthorize("hasAuthority('skill:update')")
    public ApiResponse<Object> setStatus(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(skillService.toVO(
                skillService.setEnabled(id, Boolean.TRUE.equals(body.get("enabled")))));
    }

    /** 删除（引用校验：默认/执行记录 → 409）。 */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('skill:delete')")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        skillService.delete(id);
        return ApiResponse.ok();
    }

    /** 版本列表。 */
    @GetMapping("/{id}/versions")
    @PreAuthorize("hasAuthority('skill:manage')")
    public ApiResponse<List<Map<String, Object>>> versions(@PathVariable Long id) {
        return ApiResponse.ok(skillService.versionsOf(id));
    }

    /**
     * 给已有 Skill 追加一个版本（A7 前置）。
     *
     * <p>为什么不能靠 {@code POST /skills}：那个接口对已存在的编码一律 409，它是"建 Skill"而不是
     * "加版本"。没有本端点，每条 Skill 永远只有一个版本，「换版」就没有可换的对象。</p>
     *
     * <p>权限用 {@code skill:update}（与"改配置"同级）：追加版本不改变哪一版在生效——
     * 它只新增一个候选，生效与否要靠【换版】。真正影响生产的动作在 {@code skill:version-ops} 上。</p>
     */
    @PostMapping(value = "/{id}/versions", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('skill:update')")
    public ApiResponse<Map<String, Object>> addVersion(@PathVariable Long id,
                                                       @RequestParam("file") MultipartFile file)
            throws IOException {
        String markdown = new String(file.getBytes(), StandardCharsets.UTF_8);
        return ApiResponse.ok(skillService.addVersion(id, markdown,
                currentUser().getId(), currentUser().getName()));
    }

    /**
     * 版本启停（A7 前置）。
     *
     * <p><b>为什么不复用 {@code skill:update}</b>：那个点已授给开发，语义是"改 Skill 配置"。
     * 而版本启停直接决定下一个需求走哪个版本的提示词，是影响生产行为的开关，不该随"改配置"
     * 一起放出去。权限点见 V51，只授平台管理员。</p>
     *
     * <p>回执里的 {@code blockedNextRun} 是有意设计的：停用的如果正是默认版本，
     * 操作者必须在<b>点下按钮的那一刻</b>知道下一次装配会阻断，而不是等下一个需求跑挂。</p>
     */
    @PutMapping("/{id}/versions/{versionId}/status")
    @PreAuthorize("hasAuthority('skill:version-ops')")
    public ApiResponse<Map<String, Object>> setVersionStatus(@PathVariable Long id,
                                                            @PathVariable Long versionId,
                                                            @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(skillService.setVersionStatus(id, versionId,
                Boolean.TRUE.equals(body.get("enabled")),
                currentUser().getId(), currentUser().getName()));
    }

    /**
     * 换版（A7 的「换版需确认」）。
     *
     * <p>为什么要这个端点：{@code skill.default_version} 原本只有"上传新版本"会改它，
     * 于是"上传 v2 之后想用回 v1"在产品里做不到。这里给一个显式动作，
     * 并且要求调用方带上 {@code version}——不提供 `/default-version/latest` 这种隐式写法，
     * 避免"点一下就悄悄换到最新的"这种用户事后说不清的操作。</p>
     */
    @PutMapping("/{id}/default-version")
    @PreAuthorize("hasAuthority('skill:version-ops')")
    public ApiResponse<Map<String, Object>> setDefaultVersion(@PathVariable Long id,
                                                             @RequestBody Map<String, Object> body) {
        Object version = body == null ? null : body.get("version");
        return ApiResponse.ok(skillService.setDefaultVersion(id,
                version == null ? null : String.valueOf(version),
                currentUser().getId(), currentUser().getName()));
    }

    /**
     * 重建内容基线（P0-2b）：把该版本当前库里的正文认定为合法版本，解开 422 死路。
     *
     * <p><b>权限刻意不复用 {@code skill:update}</b>：那个权限点的语义是"改配置"，
     * 而本动作是"把当前内容认定为合法"——它能让一次越权改动从此不再被拦。
     * 复用会让"顺手把 skill:update 授给开发"变成"顺手授出合法化篡改的能力"，
     * 且没人会注意到。权限点见 V50，只授平台管理员。</p>
     *
     * <p><b>这是显式动作，不是自动修复</b>：装配期发现不一致仍然一律 422，
     * 没有任何路径会自动重算基线（否则改一次库、重启一次就合法了）。</p>
     */
    @PostMapping("/{id}/versions/{versionId}/rebaseline")
    @PreAuthorize("hasAuthority('skill:rebaseline')")
    public ApiResponse<Map<String, Object>> rebaseline(@PathVariable Long id,
                                                       @PathVariable Long versionId) {
        return ApiResponse.ok(skillService.rebaseline(id, versionId,
                currentUser().getId(), currentUser().getName()));
    }
}
