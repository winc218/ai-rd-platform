package com.bank.aird.service.insights;

import com.bank.aird.config.ClaimConfig;
import com.bank.aird.config.InsightsConfig;
import com.bank.aird.dto.insights.PatrolItemVO;
import com.bank.aird.dto.insights.PatrolVO;
import com.bank.aird.dto.insights.ThresholdVO;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.StageBlockRecord;
import com.bank.aird.enums.EscalationLevel;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.RoleEnum;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.StageBlockRecordRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import com.bank.aird.repository.insights.ApprRow;
import com.bank.aird.repository.insights.AuditHopRow;
import com.bank.aird.repository.insights.ClaimRow;
import com.bank.aird.repository.insights.IngestRow;
import com.bank.aird.repository.insights.ReqRow;
import com.bank.aird.service.StageRolePolicy;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 定时巡检的 7 类判据（P1–P7）—— <b>只报不处置</b>。
 *
 * <p><b>本类绝不写库</b>：没有 save / update / delete，也没有通知、没有"顺手把任务置 FAILED"。
 * 处置一律回原页面按权限执行（PRD §5.4 与 N4 铁律）。这条是产品承诺，不是实现细节。</p>
 *
 * <p><b>不使用时间窗</b>：7 类判据全部是"现在 - 阈值"，与 {@code windowDays} 无关
 * ——巡检要回答"现在有没有异常"，不是"最近 30 天有没有异常"。
 * 一个挂了 40 天的强制人工升级，恰好不在"近 30 天"里，而它正是最该报的那条。</p>
 *
 * <p><b>为什么 P2/P4 复用 {@link InsightsRows}</b>：它们的判据与二区卡片 M9/M10 完全相同，
 * 只差"有没有窗口"。两处各写一份，迟早出现"卡片说 3 条、巡检说 2 条"。
 * 本类只负责"把这些行变成清单条目"。</p>
 */
@Service
public class InsightsPatrolService {

    /** 页面顶部固定文案（PRD §5.4）。服务端下发，保证承诺与实现同在代码库内。 */
    public static final String READ_ONLY_NOTICE =
            "本巡检只做发现与提示，不代为提交、不自动改变任何单据状态；处置请在对应需求页按权限执行。";

    /**
     * P2 / P7 是"状态类"判据，<b>没有可调阈值</b>（报告缺失看的是"有没有可用报告"，
     * 认领异常看的是"状态是不是异常"）。给它们编一个配置键会让人以为调了有用，
     * 所以 {@code configKey} 给 {@code null}（可判的事实），这句说明单独放 {@code configKeyNote}。
     */
    private static final String NO_THRESHOLD_NOTE = "无阈值·按当前状态实时判定";

    /**
     * severity：数字越大越该先看。
     *
     * <p>排序理由：生成任务卡在 RUNNING（P6）与连续打回达上限（P5）说明**流水线停了**，
     * 而 P2/P4 是"卡住了但还在跑"，P3/P7 是"需要人看一眼"。同类按等待时长降序。</p>
     */
    private static final Map<String, Integer> SEVERITY = Map.of(
            "P6", 4, "P5", 4, "P1", 3, "P7", 3, "P3", 2, "P4", 2, "P2", 1);

    private final InsightsConfig insightsConfig;
    private final ClaimConfig claimConfig;
    private final RequirementRepository requirementRepository;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final StageApprovalRepository stageApprovalRepository;
    private final StageBlockRecordRepository stageBlockRecordRepository;
    private final TestReportIngestRepository testReportIngestRepository;
    private final AuditLogRepository auditLogRepository;
    private final GenerationTaskRepository generationTaskRepository;
    private final StageRolePolicy stageRolePolicy;

    /**
     * @param insightsConfig              阈值来源
     * @param claimConfig                 P1 的跨配置对齐值（{@code app.claim.remind-days}）
     * @param requirementRepository       需求行
     * @param codeGenTaskRepository       认领行（P1/P7）
     * @param stageApprovalRepository     强制人工升级（P5）
     * @param stageBlockRecordRepository  阻断（P3）
     * @param testReportIngestRepository  报告回执（P2）
     * @param auditLogRepository          阶段流转（P4）
     * @param generationTaskRepository    RUNNING 卡住（P6）
     * @param stageRolePolicy             P6 的责任角色
     */
    public InsightsPatrolService(InsightsConfig insightsConfig,
                                 ClaimConfig claimConfig,
                                 RequirementRepository requirementRepository,
                                 CodeGenTaskRepository codeGenTaskRepository,
                                 StageApprovalRepository stageApprovalRepository,
                                 StageBlockRecordRepository stageBlockRecordRepository,
                                 TestReportIngestRepository testReportIngestRepository,
                                 AuditLogRepository auditLogRepository,
                                 GenerationTaskRepository generationTaskRepository,
                                 StageRolePolicy stageRolePolicy) {
        this.insightsConfig = insightsConfig;
        this.claimConfig = claimConfig;
        this.requirementRepository = requirementRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.stageApprovalRepository = stageApprovalRepository;
        this.stageBlockRecordRepository = stageBlockRecordRepository;
        this.testReportIngestRepository = testReportIngestRepository;
        this.auditLogRepository = auditLogRepository;
        this.generationTaskRepository = generationTaskRepository;
        this.stageRolePolicy = stageRolePolicy;
    }

    /**
     * 跑一次巡检。
     *
     * @param now 截至时刻（注入而不是内部 {@code Instant.now()}：测试要能定死"现在"）
     * @return 巡检清单
     */
    public PatrolVO patrol(Instant now) {
        Map<Long, ReqRow> reqById = loadAllRequirements();
        List<ClaimRow> claims = codeGenTaskRepository.findClaimRows();

        List<PatrolItemVO> items = new ArrayList<>();
        items.addAll(p1ClaimTimeout(claims, reqById, now));
        items.addAll(p2ReportMissing(reqById));
        items.addAll(p3BlockStalled(reqById, now));
        items.addAll(p4GateStalled(reqById, now));
        items.addAll(p5EscalationUnresponded(reqById, now));
        items.addAll(p6GenerationStuck(reqById, now));
        items.addAll(p7ClaimException(claims, reqById));

        items.sort(Comparator
                .comparingInt((PatrolItemVO it) -> SEVERITY.getOrDefault(it.code(), 0)).reversed()
                .thenComparing(it -> it.waitedMillis() == null ? 0L : it.waitedMillis(),
                        Comparator.reverseOrder())
                .thenComparing(it -> it.requirementId() == null ? 0L : it.requirementId()));

        Map<String, Long> byCode = new LinkedHashMap<>();
        for (String code : List.of("P1", "P2", "P3", "P4", "P5", "P6", "P7")) {
            byCode.put(code, 0L);
        }
        for (PatrolItemVO item : items) {
            byCode.merge(item.code(), 1L, Long::sum);
        }
        return new PatrolVO(now, READ_ONLY_NOTICE, thresholds(),
                new PatrolVO.Summary(items.size(), byCode), List.copyOf(items));
    }

    /**
     * 本次实际生效的 7 条阈值（页面「判定口径」一行）。
     *
     * <p><b>P2/P7 的 {@code configKey} 是 null，不是一句中文</b>：它们是状态类判据，
     * 没有可调阈值。{@code null} 是一个可判的事实（"这项没有配置键"），
     * 说明文字走 {@code configKeyNote}。把两者塞进同一个字段，机器就没法判断有没有键。</p>
     *
     * <p>同理 {@code unit} 对这两项也是 null —— {@code "—"} 是渲染结果，不该进数据。</p>
     *
     * @return 7 条阈值，P1 带 {@code app.claim.remind-days} 的对齐值
     */
    public List<ThresholdVO> thresholds() {
        return List.of(
                new ThresholdVO("P1", "未认领超时", insightsConfig.getClaimTimeoutDays(), "天",
                        "app.insights.patrol.claim-timeout-days", null,
                        "app.claim.remind-days", (long) claimConfig.getRemindDays()),
                new ThresholdVO("P2", "报告缺失", 0L, null, null, NO_THRESHOLD_NOTE, null, null),
                new ThresholdVO("P3", "阻断未处置", insightsConfig.getBlockStallDays(), "天",
                        "app.insights.patrol.block-stall-days", null, null, null),
                new ThresholdVO("P4", "卡点长期未确认", insightsConfig.getStallDays(), "天",
                        "app.insights.patrol.stall-days", null, null, null),
                new ThresholdVO("P5", "连续打回达上限未响应", insightsConfig.getEscalationDays(), "天",
                        "app.insights.patrol.escalation-days", null, null, null),
                new ThresholdVO("P6", "生成任务 RUNNING 超时", insightsConfig.getRunningTimeoutMinutes(), "分钟",
                        "app.insights.patrol.running-timeout-minutes", null,
                        "app.generation.stale-minutes", insightsConfig.getGenerationStaleMinutes()),
                new ThresholdVO("P7", "认领异常", 0L, null, null, NO_THRESHOLD_NOTE, null, null));
    }

    // ==================== P1–P7 ====================

    /**
     * P1 未认领超时：WAIT_APPROVE 且已等超过阈值。
     *
     * @param claims  认领行
     * @param reqById 需求投影
     * @param now     截至时刻
     * @return 命中项
     */
    private List<PatrolItemVO> p1ClaimTimeout(List<ClaimRow> claims, Map<Long, ReqRow> reqById, Instant now) {
        long thresholdMillis = insightsConfig.getClaimTimeoutDays() * 86_400_000L;
        List<PatrolItemVO> out = new ArrayList<>();
        for (ClaimRow claim : claims) {
            if (claim.claimStatus() != com.bank.aird.enums.ClaimStatus.WAIT_APPROVE
                    || claim.approveWaitingSince() == null) {
                continue;
            }
            long waited = Duration.between(claim.approveWaitingSince(), now).toMillis();
            if (waited <= thresholdMillis) {
                continue;
            }
            ReqRow req = reqById.get(claim.requirementId());
            String code = codeOf(req, claim.requirementId());
            out.add(new PatrolItemVO("P1", "CLAIM_TIMEOUT",
                    code + " 等待你 approve 认领已 " + (waited / 86_400_000L) + " 天（阈值 "
                            + insightsConfig.getClaimTimeoutDays() + " 天）",
                    claim.requirementId(), code, req == null ? null : req.title(), null,
                    waited, humanWait(waited),
                    "阈值 " + insightsConfig.getClaimTimeoutDays() + " 天",
                    List.of(RoleEnum.REQ_MANAGER.name()), claim.leaderId(),
                    "在 GitLab approve；或走既有 claim:remind 催办",
                    "/requirements/" + claim.requirementId(), Map.of(), false));
        }
        return out;
    }

    /**
     * P2 报告缺失（与 M9 同一判据，<b>不设窗口</b>）。
     *
     * @param reqById 全部需求
     * @return 命中项
     */
    private List<PatrolItemVO> p2ReportMissing(Map<Long, ReqRow> reqById) {
        List<ReqRow> candidates = reqById.values().stream()
                .filter(r -> r.status() != null && InsightsRows.REPORT_CANDIDATE_STATUSES.contains(r.status()))
                .toList();
        if (candidates.isEmpty()) {
            return List.of();
        }
        List<Long> ids = candidates.stream().map(ReqRow::id).toList();
        List<IngestRow> ingests = testReportIngestRepository.findInsightsRows(ids);
        Map<Long, List<IngestRow>> byReq = new LinkedHashMap<>();
        for (IngestRow row : ingests) {
            byReq.computeIfAbsent(row.requirementId(), k -> new ArrayList<>()).add(row);
        }
        List<PatrolItemVO> out = new ArrayList<>();
        for (ReqRow candidate : candidates) {
            InsightsRows.ReportGap gap = InsightsRows.reportGap(List.of(candidate), ingests);
            if (gap.isEmpty()) {
                continue;
            }
            boolean noReport = gap.noReport() > 0L;
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("noReport", gap.noReport());
            extra.put("notVerified", gap.notVerified());
            String title = noReport
                    ? candidate.code() + " 未收到可绑定报告"
                    : candidate.code() + " 的报告均不成立（归属未校验/解析失败）";
            out.add(new PatrolItemVO("P2", "REPORT_MISSING", title,
                    candidate.id(), candidate.code(), candidate.title(), null, null,
                    noReport ? "未收到报告" : "报告不成立",
                    "无可绑定报告",
                    List.of(RoleEnum.DEVELOPER.name(), RoleEnum.QA.name()), null,
                    "在需求详情页上传可绑定报告（receipt_state ∈ {PASS, FAIL} 且归属 VERIFIED）",
                    "/requirements/" + candidate.id(), extra, false));
        }
        return out;
    }

    /**
     * P3 阻断未处置超过阈值。
     *
     * <p><b>用"造一条带明确时间差的记录"验</b>，不用演示库种子状态验——种子那条
     * {@code createdAt} 是播种时刻，放 3 天它自己就会变成命中，断言会随时间自己变红
     * （设计 §7 T04 判据 4）。</p>
     *
     * @param reqById 需求投影
     * @param now     截至时刻
     * @return 命中项
     */
    private List<PatrolItemVO> p3BlockStalled(Map<Long, ReqRow> reqById, Instant now) {
        long thresholdMillis = insightsConfig.getBlockStallDays() * 86_400_000L;
        List<PatrolItemVO> out = new ArrayList<>();
        for (StageBlockRecord block : stageBlockRecordRepository.findByActionIsNullOrderByCreatedAtDesc()) {
            if (block.getCreatedAt() == null) {
                continue;
            }
            long waited = Duration.between(block.getCreatedAt(), now).toMillis();
            if (waited <= thresholdMillis) {
                continue;
            }
            ReqRow req = reqById.get(block.getRequirementId());
            String code = codeOf(req, block.getRequirementId());
            MergedStageEnum stage = block.getStage();
            out.add(new PatrolItemVO("P3", "BLOCK_STALL",
                    code + " 在" + (stage == null ? "" : stage.getLabel()) + "已阻断 "
                            + (waited / 86_400_000L) + " 天未处置，重试 " + block.getRetryRounds() + " 轮",
                    block.getRequirementId(), code, req == null ? null : req.title(),
                    stage == null ? null : stage.name(), waited, humanWait(waited),
                    "阈值 " + insightsConfig.getBlockStallDays() + " 天",
                    List.of(RoleEnum.REQ_MANAGER.name(), RoleEnum.DEVELOPER.name()), null,
                    "在需求详情页选择「放行 / 重试 / 终止」之一",
                    "/requirements/" + block.getRequirementId(), Map.of(), false));
        }
        return out;
    }

    /**
     * P4 卡点长期未确认（与 M10 同一判据，<b>不设窗口</b>）。
     *
     * @param reqById 需求投影
     * @param now     截至时刻
     * @return 命中项
     */
    private List<PatrolItemVO> p4GateStalled(Map<Long, ReqRow> reqById, Instant now) {
        Instant lookbackFrom = now.minus(Duration.ofDays(insightsConfig.getStallLookbackDays()));
        List<AuditHopRow> hops = auditLogRepository.findHops(lookbackFrom, now);
        Map<Long, List<AuditHopRow>> hopsByReq = new LinkedHashMap<>();
        for (AuditHopRow hop : hops) {
            hopsByReq.computeIfAbsent(hop.requirementId(), k -> new ArrayList<>()).add(hop);
        }
        InsightsRows.StalledGates stalled = InsightsRows.stalledGates(
                new ArrayList<>(reqById.values()), hopsByReq, now,
                insightsConfig.getStallDays(), insightsConfig.getStallLookbackDays());
        List<PatrolItemVO> out = new ArrayList<>();
        for (var item : stalled.items()) {
            RequirementStatus status = RequirementStatus.valueOf(item.status());
            MergedStageEnum confirmStage = status.getStage();
            List<String> roles = confirmStage == null || confirmStage.getConfirmRole() == null
                    ? List.of(RoleEnum.REQ_MANAGER.name())
                    : List.of(confirmStage.getConfirmRole().name());
            String stageLabel = confirmStage == null ? "" : "在" + confirmStage.getLabel();
            String waitedText = item.approximate()
                    ? "≥ " + item.waitedDays() + " 天（进入时刻早于可查范围）"
                    : item.waitedDays() + " 天";
            out.add(new PatrolItemVO("P4", "GATE_STALL",
                    item.code() + " 卡" + stageLabel + "已 " + item.waitedDays() + " 天未确认（阈值 "
                            + insightsConfig.getStallDays() + " 天）",
                    item.requirementId(), item.code(), item.title(), item.stage(),
                    item.approximate() ? null : item.waitedDays() * 86_400_000L,
                    waitedText,
                    "阈值 " + insightsConfig.getStallDays() + " 天",
                    roles, null,
                    "在需求详情页按权限确认该卡点",
                    "/requirements/" + item.requirementId(), Map.of(), item.approximate()));
        }
        return out;
    }

    /**
     * P5 连续打回达上限且未响应。
     *
     * @param reqById 需求投影
     * @param now     截至时刻
     * @return 命中项
     */
    private List<PatrolItemVO> p5EscalationUnresponded(Map<Long, ReqRow> reqById, Instant now) {
        Instant threshold = now.minus(Duration.ofDays(insightsConfig.getEscalationDays()));
        List<PatrolItemVO> out = new ArrayList<>();
        for (ApprRow row : stageApprovalRepository.findForcedManualBefore(EscalationLevel.FORCED_MANUAL, threshold)) {
            ReqRow req = reqById.get(row.requirementId());
            String code = codeOf(req, row.requirementId());
            long waited = row.operateTime() == null ? 0L : Duration.between(row.operateTime(), now).toMillis();
            MergedStageEnum stage = InsightsRows.stageOf(row.stage());
            List<String> roles = stage == null || stage.getConfirmRole() == null
                    ? List.of(RoleEnum.REQ_MANAGER.name())
                    : List.of(stage.getConfirmRole().name());
            out.add(new PatrolItemVO("P5", "ESCALATION_UNRESPONDED",
                    code + " " + (stage == null ? "" : stage.getLabel()) + "连续打回达上限，已 "
                            + (waited / 86_400_000L) + " 天未响应",
                    row.requirementId(), code, req == null ? null : req.title(),
                    stage == null ? null : stage.name(), waited, humanWait(waited),
                    "阈值 " + insightsConfig.getEscalationDays() + " 天",
                    roles, null,
                    "在需求详情页转人工编辑或退回上一节点（达上限后禁止 AI 重生成）",
                    "/requirements/" + row.requirementId(), Map.of(), false));
        }
        return out;
    }

    /**
     * P6 生成任务卡在 RUNNING 超过阈值。
     *
     * <p><b>阈值必须大于启动回收阈值</b>（{@code app.generation.stale-minutes}），
     * 否则重启瞬间的正常任务会被报成异常——该耦合由 {@code InsightsConfig.@PostConstruct}
     * 在启动期硬断言，配错就起不来（本用例不在这里兜）。</p>
     *
     * @param reqById 需求投影
     * @param now     截至时刻
     * @return 命中项
     */
    private List<PatrolItemVO> p6GenerationStuck(Map<Long, ReqRow> reqById, Instant now) {
        Instant threshold = now.minus(Duration.ofMinutes(insightsConfig.getRunningTimeoutMinutes()));
        List<PatrolItemVO> out = new ArrayList<>();
        for (GenerationTask task : generationTaskRepository.findByStateAndStartedAtBefore(
                GenerationState.RUNNING, threshold)) {
            if (task.getStartedAt() == null) {
                continue;
            }
            long waited = Duration.between(task.getStartedAt(), now).toMillis();
            ReqRow req = reqById.get(task.getRequirementId());
            String code = codeOf(req, task.getRequirementId());
            MergedStageEnum stage = task.getStage();
            List<String> roles = stage == null
                    ? List.of(RoleEnum.DEVELOPER.name())
                    : stageRolePolicy.redoOwnerRoles(stage).stream().map(RoleEnum::name).toList();
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("generationTaskId", task.getId());
            extra.put("startedAt", task.getStartedAt());
            extra.put("stage", stage == null ? null : stage.name());
            out.add(new PatrolItemVO("P6", "GENERATION_RUNNING_STUCK",
                    code + " " + (stage == null ? "" : stage.getLabel()) + "生成任务 RUNNING 已 "
                            + (waited / 60_000L) + " 分钟（阈值 "
                            + insightsConfig.getRunningTimeoutMinutes() + " 分钟）",
                    task.getRequirementId(), code, req == null ? null : req.title(),
                    stage == null ? null : stage.name(), waited, humanWait(waited),
                    "阈值 " + insightsConfig.getRunningTimeoutMinutes() + " 分钟",
                    roles, null,
                    "巡检只报不处置：重启应用会由启动回收把超时任务置 FAILED；也可在需求页手动重试",
                    "/requirements/" + task.getRequirementId(), extra, false));
        }
        return out;
    }

    /**
     * P7 认领异常。
     *
     * @param claims  认领行
     * @param reqById 需求投影
     * @return 命中项
     */
    private List<PatrolItemVO> p7ClaimException(List<ClaimRow> claims, Map<Long, ReqRow> reqById) {
        List<PatrolItemVO> out = new ArrayList<>();
        for (ClaimRow claim : claims) {
            if (claim.claimStatus() != com.bank.aird.enums.ClaimStatus.CLAIM_EXCEPTION) {
                continue;
            }
            ReqRow req = reqById.get(claim.requirementId());
            String code = codeOf(req, claim.requirementId());
            out.add(new PatrolItemVO("P7", "CLAIM_EXCEPTION", code + " 认领异常待处置",
                    claim.requirementId(), code, req == null ? null : req.title(), null,
                    null, "认领异常",
                    "状态类判据，无阈值",
                    List.of(RoleEnum.REQ_MANAGER.name(), RoleEnum.PLATFORM_ADMIN.name()), claim.leaderId(),
                    "在需求详情页重新发起认领，或由平台管理员排查身份/凭据",
                    "/requirements/" + claim.requirementId(), Map.of(), false));
        }
        return out;
    }

    // ==================== 工具 ====================

    /**
     * 全库需求投影（巡检不设窗口）。
     *
     * <p>用 {@code Instant.EPOCH} 当 {@code from}：Q-REQ 的谓词是
     * {@code archived = false OR createdAt >= :from}，把下界放到纪元起点等价于"全都要"。
     * requirement 表体量假设"每客户 &lt; 1 万行"（设计 §9.2 R6），可以这么做。</p>
     *
     * @return 需求 ID → 投影
     */
    private Map<Long, ReqRow> loadAllRequirements() {
        Map<Long, ReqRow> out = new LinkedHashMap<>();
        for (ReqRow row : requirementRepository.findInsightsRows(Instant.EPOCH)) {
            out.put(row.id(), row);
        }
        return out;
    }

    /**
     * 需求编号；需求已被清时回落到 {@code #id}，避免标题里出现空白。
     *
     * @param req          需求投影（可为 null）
     * @param requirementId 需求 ID
     * @return 编号
     */
    private String codeOf(ReqRow req, Long requirementId) {
        if (req != null && req.code() != null) {
            return req.code();
        }
        return requirementId == null ? "未知需求" : "#" + requirementId;
    }

    /**
     * 毫秒 → 人话（「3 天 4 小时」/「2 小时 5 分钟」/「42 分钟」）。
     *
     * @param millis 毫秒
     * @return 文案
     */
    private String humanWait(long millis) {
        long days = millis / 86_400_000L;
        long hours = (millis % 86_400_000L) / 3_600_000L;
        long minutes = (millis % 3_600_000L) / 60_000L;
        if (days > 0) {
            return hours > 0 ? days + " 天 " + hours + " 小时" : days + " 天";
        }
        if (hours > 0) {
            return minutes > 0 ? hours + " 小时 " + minutes + " 分钟" : hours + " 小时";
        }
        return minutes + " 分钟";
    }
}
