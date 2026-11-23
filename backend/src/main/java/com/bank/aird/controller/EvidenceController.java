package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.evidence.EvidenceAssessment;
import com.bank.aird.dto.evidence.EvidenceExportRow;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.RbacService;
import com.bank.aird.service.evidence.EvidenceExportService;
import com.bank.aird.service.evidence.EvidenceFactsCollector;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
public class EvidenceController extends BaseController {

    private final EvidenceFactsCollector factsCollector;
    private final EvidenceExportService exportService;
    private final AuditLogService auditLogService;
    private final RbacService rbacService;

    /** 导出权限点（唯一真值，V39 建、V40 补授需求管理员）。 */
    static final String PERMISSION_EXPORT = "evidence:export";

    public EvidenceController(EvidenceFactsCollector factsCollector,
                              EvidenceExportService exportService,
                              AuditLogService auditLogService,
                              RbacService rbacService) {
        this.factsCollector = factsCollector;
        this.exportService = exportService;
        this.auditLogService = auditLogService;
        this.rbacService = rbacService;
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

    /**
     * 导出证据审计（CSV 为主、JSON 同源副件，AC-7）。
     *
     * <p><b>为什么要独立权限点 {@code evidence:export}</b>：导出件含全阶段内容与「为什么不是上一档」，
     * 是审计材料。复用 {@code menu:system} 会把业务/QA 挡在外面（只能找管理员代导），
     * 复用 {@code report:ingest} 则把「交证据」与「导出审计」的责任人混在一起。</p>
     *
     * <p><b>写一条审计</b>：导出是用户显式动作，写 {@code EVIDENCE_EXPORT} 留痕（与其它导出接口一致）。
     * 除这一条之外，本方法不写任何业务表、不调任何外部接口。</p>
     *
     * <p><b>为什么这里是显式鉴权而不是 {@code @PreAuthorize}</b>：403 必须说明后果。
     * 注解被拒时只能给一句通用的「无权限」，而这条 403 要回答的是「为什么开发能看却不能导」——
     * 「导出件会离开系统」就是全部理由。判断仍走 {@link RbacService#hasPermission}，
     * 与注解背后的权限来源是同一份数据，没有第二套权限体系。</p>
     *
     * @param id     需求 ID
     * @param format csv / json
     * @return 附件字节
     */
    @GetMapping("/requirements/{id}/evidence/export")
    public ResponseEntity<byte[]> exportEvidence(@PathVariable Long id,
                                                 @RequestParam(defaultValue = "csv") String format) {
        Requirement requirement = factsCollector.findRequirement(id)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + id));
        User actor = currentUser();
        if (!rbacService.hasPermission(actor.getId(), PERMISSION_EXPORT)) {
            // 「去哪儿申请」比「你没权限」有用：这是本端点唯一的解释机会
            throw BusinessException.forbidden("缺少权限点 " + PERMISSION_EXPORT
                    + "：导出件会离开系统（含全阶段证据、身份锚与「为什么不是上一档」），"
                    + "属投产/审计材料，仅平台管理员、需求管理员与 QA 可导出；"
                    + "开发人员可查看需求详情里的证据等级，但不能导出。");
        }
        List<EvidenceAssessment> assessments = factsCollector.flatten(factsCollector.collectAll(id));
        List<EvidenceExportRow> rows = exportService.toRows(requirement, assessments);
        String normalized = format == null ? "csv" : format.trim().toLowerCase(java.util.Locale.ROOT);

        byte[] body;
        String filename;
        MediaType contentType;
        if ("json".equals(normalized)) {
            body = exportService.toJson(rows);
            filename = "evidence-" + exportService.fileNameBase(requirement) + ".json";
            contentType = MediaType.APPLICATION_JSON;
        } else if ("csv".equals(normalized)) {
            body = exportService.toCsv(rows);
            filename = "evidence-" + exportService.fileNameBase(requirement) + ".csv";
            contentType = MediaType.parseMediaType("text/csv;charset=UTF-8");
        } else {
            throw BusinessException.badRequest("不支持的导出格式：" + format + "（仅 csv / json）");
        }

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("format", normalized);
        detail.put("rows", rows.size());
        auditLogService.log(id, actor.getId(), actor.getName(), "EVIDENCE_EXPORT", null, null, detail);

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + filename)
                .contentType(contentType)
                .body(body);
    }
}
