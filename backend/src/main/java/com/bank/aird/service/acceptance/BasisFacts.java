package com.bank.aird.service.acceptance;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.AcceptanceBasis;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.BasisKind;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 依据 → 事实记录 的唯一桥梁：<b>挂载时校验归属并取快照</b>，<b>展示时批量取当前结论</b>。
 *
 * <h3>为什么校验"属于本需求"是这两个事实源上唯一有实质校验力的地方</h3>
 * <p>{@code factId} 是前端从<b>选择器</b>点出来的，不是人手打的。所以"不存在/不属于本需求"
 * 只可能是前端 bug 或构造请求，按 400 处理（设计 §4.5）。而"挂载后记录消失"
 * （{@code FACT_VANISHED}）<b>不阻断、不报错</b>，只呈现——两者是两种输入，处理方式不同。</p>
 *
 * <h3>为什么快照存"关键结论投影"而不是整行</h3>
 * <p>报告行有 20 多列（含覆盖率、失败用例清单），校验记录行还有 diff 摘要。全存等于把
 * 事实表的形状复制进依据表，以后事实表加一列就要问"要不要回填历史快照"。
 * 这里只存判断"结论有没有变"用得到的那几项。</p>
 *
 * <h3>为什么比较时用 Map 相等而不是字符串相等</h3>
 * <p>JSON 字符串比较会被<b>字段顺序</b>与<b>时间格式</b>变化打挂（设计 §2.1 第四段）：
 * 同一份结论序列化两次可能不同，于是"结论没变"被误报成"结论变了"。
 * {@link Map#equals} 是按 key 逐一比的，与顺序无关。</p>
 */
@Component
public class BasisFacts {

    /** 报告 / 校验记录里"日子"的展示格式（只用于 factLabel，不参与判定）。 */
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd")
            .withZone(ZoneId.systemDefault());

    private final TestReportIngestRepository reportIngestRepository;
    private final CodeGenVerifyRecordRepository verifyRecordRepository;
    private final CodeGenTaskRepository codeGenTaskRepository;

    public BasisFacts(TestReportIngestRepository reportIngestRepository,
                      CodeGenVerifyRecordRepository verifyRecordRepository,
                      CodeGenTaskRepository codeGenTaskRepository) {
        this.reportIngestRepository = reportIngestRepository;
        this.verifyRecordRepository = verifyRecordRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
    }

    /**
     * 挂载时：校验事实记录存在且属于本需求，并返回结论快照 JSON。
     *
     * @param kind          依据类型（必须 {@link BasisKind#isFactual()}，人工声明不走这里）
     * @param factId        事实记录主键
     * @param requirementId 本 AC 所属需求
     * @return 结论快照 JSON（只含关键投影）
     * @throws BusinessException 400：记录不存在 / 不属于本需求 / factId 为空
     */
    public String snapshotFor(BasisKind kind, Long factId, Long requirementId) {
        if (factId == null) {
            throw BusinessException.badRequest("依据 kind=" + kind + " 必须提供 factId");
        }
        if (kind == BasisKind.REPORT_INGEST) {
            TestReportIngest row = reportIngestRepository.findById(factId)
                    .orElseThrow(() -> BusinessException.badRequest("测试报告接收记录不存在: " + factId));
            if (!Objects.equals(row.getRequirementId(), requirementId)) {
                throw BusinessException.badRequest("该测试报告接收记录不属于本需求（报告归属需求 "
                        + row.getRequirementId() + "，本需求 " + requirementId + "）");
            }
            return JsonUtil.toJson(reportVerdict(row));
        }
        if (kind == BasisKind.COMMIT_VERIFY) {
            CodeGenVerifyRecord row = verifyRecordRepository.findById(factId)
                    .orElseThrow(() -> BusinessException.badRequest("代码提交校验记录不存在: " + factId));
            Long ownerRequirementId = codeGenTaskRepository.findById(row.getCodeGenTaskId())
                    .map(CodeGenTask::getRequirementId).orElse(null);
            if (!Objects.equals(ownerRequirementId, requirementId)) {
                throw BusinessException.badRequest("该代码提交校验记录不属于本需求（其生成任务归属需求 "
                        + ownerRequirementId + "，本需求 " + requirementId + "）");
            }
            return JsonUtil.toJson(verifyVerdict(row));
        }
        throw BusinessException.badRequest("依据 kind=" + kind + " 不指向事实记录，不需要快照");
    }

    /**
     * 展示时：一批依据行 → {@code factId → 当前结论 JSON}。
     *
     * <p>缺失的 factId 表示"现在查不到这条记录"（{@code FACT_VANISHED}）——
     * 不抛异常、不阻断：依据是不是还有效，与这条 AC 是否已验收是两件事。</p>
     *
     * <p><b>渲染时也复核归属</b>：记录还在但它已不属于本需求（只可能来自DB直改），
     * 按"查不到"处理比显示"平台已核实"诚实。归属判断与挂载时同一条口径
     * （报告看 {@code requirement_id}，校验记录经 {@code code_gen_task.requirement_id}）。</p>
     *
     * <p>人工声明不参与（它没有事实可查）。实现上按类型做批量 {@code findAllById}，
     * 不做逐行查询：一屏可能有几十条依据。</p>
     */
    public Map<Long, String> currentSnapshots(Collection<AcceptanceBasis> rows, Long requirementId) {
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        Set<Long> reportIds = new LinkedHashSet<>();
        Set<Long> verifyIds = new LinkedHashSet<>();
        for (AcceptanceBasis row : rows) {
            if (row.getFactId() == null || row.getKind() == null) {
                continue;
            }
            if (row.getKind() == BasisKind.REPORT_INGEST) {
                reportIds.add(row.getFactId());
            } else if (row.getKind() == BasisKind.COMMIT_VERIFY) {
                verifyIds.add(row.getFactId());
            }
        }
        Map<Long, String> result = new HashMap<>();
        if (!reportIds.isEmpty()) {
            for (TestReportIngest row : reportIngestRepository.findAllById(reportIds)) {
                if (requirementId != null && !Objects.equals(row.getRequirementId(), requirementId)) {
                    continue;   // 记录还在，但已不属于本需求 → 按"查不到"呈现
                }
                result.put(row.getId(), JsonUtil.toJson(reportVerdict(row)));
            }
        }
        if (!verifyIds.isEmpty()) {
            List<CodeGenVerifyRecord> records = verifyRecordRepository.findAllById(verifyIds);
            Set<Long> taskIds = records.stream().map(CodeGenVerifyRecord::getCodeGenTaskId)
                    .filter(Objects::nonNull).collect(Collectors.toSet());
            Map<Long, Long> taskToRequirement = taskIds.isEmpty() ? Map.of()
                    : codeGenTaskRepository.findAllById(taskIds).stream()
                    .filter(task -> task.getRequirementId() != null)
                    .collect(Collectors.toMap(CodeGenTask::getId, CodeGenTask::getRequirementId));
            for (CodeGenVerifyRecord row : records) {
                if (requirementId != null
                        && !Objects.equals(taskToRequirement.get(row.getCodeGenTaskId()), requirementId)) {
                    continue;
                }
                result.put(row.getId(), JsonUtil.toJson(verifyVerdict(row)));
            }
        }
        return result;
    }

    /**
     * 事实记录的一句话标识（只用于展示，不参与判定）。
     *
     * <p>报告与校验记录属于<b>需求级</b>事实：界面上要能看出这条依据指向的是哪个阶段的报告、
     * 哪次校验，否则用户只看到一个数字主键（设计 §8.2 的免责口径也建立在这句话上）。</p>
     *
     * @param kind   依据类型
     * @param factId 事实记录主键
     * @return 形如「报告 #4102（测试报告生成，2026-11-26）」；记录已查不到时为「报告 #4102（已查不到）」
     */
    public String factLabel(BasisKind kind, Long factId) {
        if (kind == null || factId == null || !kind.isFactual()) {
            return null;
        }
        if (kind == BasisKind.REPORT_INGEST) {
            return reportIngestRepository.findById(factId)
                    .map(row -> "报告 #" + factId + "（"
                            + (row.getStage() == null ? "阶段未知" : row.getStage().getLabel())
                            + "，" + DAY.format(row.getIngestedAt()) + "）")
                    .orElse("报告 #" + factId + "（已查不到）");
        }
        return verifyRecordRepository.findById(factId)
                .map(row -> "校验记录 #" + factId + "（" + DAY.format(row.getVerifyTime()) + "）")
                .orElse("校验记录 #" + factId + "（已查不到）");
    }

    /**
     * 逐字段比较两份结论快照（null 与 null 视为相同；任一侧解析失败视为<b>不同</b>）。
     *
     * <p>解析失败归"不同"是刻意的：宁可让一条依据显示「结论已变化」被人工复核，
     * 也不要把两份读不懂的 JSON 判成"一致"而给出一个没人验证过的结论。</p>
     */
    public static boolean sameVerdict(String snapshotAtRecord, String currentJson) {
        if (snapshotAtRecord == null && currentJson == null) {
            return true;
        }
        Map<String, Object> left = parseVerdict(snapshotAtRecord);
        Map<String, Object> right = parseVerdict(currentJson);
        return left != null && right != null && left.equals(right);
    }

    /**
     * 结论 JSON → 有序 Map（展示用）。解析失败返回 null——"读不懂"必须能被上层看见，
     * 不能静默变成"没有结论"。
     *
     * @param json 结论快照 JSON（可为 null）
     * @return 字段 Map 或 null
     */
    public static Map<String, Object> parseVerdict(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        return JsonUtil.fromJson(json, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
        });
    }

    private static Map<String, Object> reportVerdict(TestReportIngest row) {
        Map<String, Object> verdict = new LinkedHashMap<>();
        verdict.put("receiptState", row.getReceiptState() == null ? null : row.getReceiptState().name());
        verdict.put("ownership", row.getOwnership() == null ? null : row.getOwnership().name());
        verdict.put("commitSha", row.getCommitSha());
        verdict.put("caseCount", row.getCaseCount());
        return verdict;
    }

    private static Map<String, Object> verifyVerdict(CodeGenVerifyRecord row) {
        Map<String, Object> verdict = new LinkedHashMap<>();
        verdict.put("passed", row.getPassed());
        verdict.put("commitExists", row.getCommitExists());
        verdict.put("changedFileCount", row.getChangedFileCount());
        verdict.put("identityMatched", row.getIdentityMatched());
        return verdict;
    }
}
