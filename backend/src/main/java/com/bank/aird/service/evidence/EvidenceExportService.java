package com.bank.aird.service.evidence;

import com.bank.aird.common.JsonUtil;
import com.bank.aird.dto.evidence.EvidenceAssessment;
import com.bank.aird.dto.evidence.EvidenceExportRow;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.enums.ChangedCountSource;
import com.bank.aird.enums.EvidenceLevel;
import com.bank.aird.enums.EvidenceReasonCode;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.StageApprovalRepository;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 审计导出（AC-7）：CSV（UTF-8 BOM）+ JSON，<b>同一份行对象</b>渲染。
 *
 * <p><b>为什么 CSV 为主</b>：客户侧审计/合规角色只认 Excel，双击即开；JSON 给二次处理与自动化核对。</p>
 *
 * <p><b>三条硬规矩</b>（都有测试）：</p>
 * <ol>
 *   <li>CSV 与 JSON 必须由同一个 {@code List<EvidenceExportRow>} 渲染，表头只有 {@link #HEADERS} 一份；</li>
 *   <li>每格必有值：空白会被读成"这里没问题"，而事实往往是"这里没查"；</li>
 *   <li>占位词封闭集合：{@code 未采集 / 不适用 / 未登记} + 三个专用句，禁用 {@code - / — / N/A}。</li>
 * </ol>
 *
 * <p><b>本类只读库</b>：不调用任何 Git 平台接口，也不改任何业务表。导出是一次读操作 +
 * 一条审计（审计由控制器写，属用户显式动作）。</p>
 */
@Service
public class EvidenceExportService {

    /** 列顺序（不可变，设计 §6.2 + V41 追加的两列）。 */
    public static final List<String> HEADERS = List.of(
            "需求编号", "需求标题", "阶段序号", "阶段名称", "阶段状态",
            "证据等级", "证据等级说明", "身份锚", "身份锚说明", "为什么不是上一档",
            "判定依据", "被验提交(全sha)", "被验提交(短sha)", "分支", "作者邮箱(自述)",
            "报告所在提交(全sha)", "报告接收时间", "数据完整性", "判定时间",
            // V41 追加：E4 有了真值，导出件才可能回答「报告是不是产生于代码之后」。
            // 追加在末尾而不是插在中间：§6.2 的 19 列顺序是不可变的，§6.4 还引用了「第 18 列」。
            "祖先关系", "为什么不是 E4");

    /** 占位词：平台有能力取、但这次没取到。 */
    public static final String NOT_COLLECTED = com.bank.aird.enums.AncestryState.NOT_COLLECTED;
    /** 占位词：该阶段/该列在语义上不存在。 */
    public static final String NOT_APPLICABLE = com.bank.aird.enums.AncestryState.NOT_APPLICABLE;
    /** 占位词：需要人登记而人没登记。 */
    public static final String NOT_REGISTERED = "未登记";
    /** 专用句：上传通道没有 E3 能力。 */
    public static final String UPLOAD_ONLY = "无（本期仅有上传通道）";
    /** 专用句：已达本平台可达上限。 */
    public static final String AT_CAP = "不适用（已是本平台可达上限）";
    /** 专用句：本期不实现。 */
    public static final String NOT_IMPLEMENTED = "不适用（本期不实现）";
    /** 专用句：E3 都没成立，谈不上「为什么不是 E4」。 */
    public static final String NO_ORDERING_YET = "不适用（E3 未成立，无从判断先后）";
    /** 专用句：该阶段没有报告通道，不存在 E4 这一档。 */
    public static final String NO_REPORT_CHANNEL = "不适用（该阶段没有报告通道）";
    /** 专用句：报告接收时间不存在（该阶段没有报告通道）。 */
    public static final String NO_REPORT = "未收到报告";

    /** 历史数据标注（设计 §6.4）。 */
    public static final String HIST_NO_TREE = "历史数据（接收时未做代码树对账，报告无法升级至 E3）";
    public static final String HIST_IMPLIED_COUNT = "历史数据（回查记录未单独记录变更文件数，E2 依据 passed 推导）";
    public static final String HIST_MISSING_COUNT = "历史数据（回查记录只有「未通过」，无法判定 E2）";
    public static final String HIST_COMPLETE = "完整（接收时已做代码树对账）";
    public static final String NO_EVIDENCE_CHAIN = "不适用（该阶段无证据链）";

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private final StageApprovalRepository stageApprovalRepository;

    public EvidenceExportService(StageApprovalRepository stageApprovalRepository) {
        this.stageApprovalRepository = stageApprovalRepository;
    }

    /**
     * 组装导出行（每个阶段一行，共 8 行）。
     *
     * @param requirement 需求
     * @param assessments 8 个阶段的评估（顺序不敏感）
     * @return 导出行（顺序按阶段序号）
     */
    public List<EvidenceExportRow> toRows(Requirement requirement, List<EvidenceAssessment> assessments) {
        List<StageApproval> approvals = stageApprovalRepository
                .findByRequirementIdOrderByOperateTimeAsc(requirement.getId());
        Instant judgedAt = Instant.now();
        List<EvidenceExportRow> rows = new ArrayList<>();
        for (MergedStageEnum stage : MergedStageEnum.values()) {
            EvidenceAssessment assessment = find(assessments, stage);
            if (assessment == null) {
                continue;
            }
            rows.add(new EvidenceExportRow(
                    nz(requirement.getCode(), NOT_REGISTERED),
                    nz(requirement.getTitle(), NOT_REGISTERED),
                    String.valueOf(stage.getOrder()),
                    stage.getLabel(),
                    stageStatus(requirement, approvals, stage),
                    assessment.level().name(),
                    nz(assessment.levelStatement(), NOT_COLLECTED),
                    assessment.anchor().name(),
                    nz(assessment.anchorStatement(), NOT_COLLECTED),
                    normalizeBlocker(assessment.nextLevelBlockerText()),
                    basis(assessment),
                    codeCommitFull(assessment),
                    shortSha(assessment),
                    nz(branchFrom(assessment), NOT_REGISTERED),
                    nz(assessment.facts().get("authorEmail"), NOT_COLLECTED),
                    reportCommit(assessment),
                    ingestedAt(assessment),
                    dataIntegrity(assessment),
                    ISO.format(judgedAt.atZone(ZoneId.systemDefault())),
                    ancestry(assessment),
                    whyNotE4(assessment)));
        }
        return rows;
    }

    /**
     * 渲染 CSV（UTF-8 BOM，Excel 双击即开）。
     *
     * @param rows 行
     * @return 带 BOM 的字节
     */
    public byte[] toCsv(List<EvidenceExportRow> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append('\uFEFF');
        sb.append(String.join(",", HEADERS)).append("\r\n");
        for (EvidenceExportRow row : rows) {
            List<String> cells = row.cells();
            for (int i = 0; i < cells.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(escape(cells.get(i)));
            }
            sb.append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 渲染 JSON（与 CSV 同源：同一批行对象）。
     *
     * @param rows 行
     * @return UTF-8 字节
     */
    public byte[] toJson(List<EvidenceExportRow> rows) {
        return JsonUtil.toJson(rows).getBytes(StandardCharsets.UTF_8);
    }

    // ---------- 取值与占位 ----------

    private EvidenceAssessment find(List<EvidenceAssessment> list, MergedStageEnum stage) {
        if (list == null) {
            return null;
        }
        for (EvidenceAssessment one : list) {
            if (one.stage() == stage) {
                return one;
            }
        }
        return null;
    }

    /** 阶段状态：有 APPROVE 留痕 → 已确认；当前所在阶段 → 进行中；其余 → 未开始。 */
    private String stageStatus(Requirement requirement, List<StageApproval> approvals, MergedStageEnum stage) {
        for (StageApproval approval : approvals) {
            if (stage.name().equals(approval.getStage()) && approval.getAction() == StageAction.APPROVE) {
                return "已确认";
            }
        }
        MergedStageEnum current = requirement.getStatus() == null ? null : requirement.getStatus().getStage();
        if (current == stage) {
            return "进行中";
        }
        return "未开始";
    }

    /** 第 11 列：{@code k=v; k=v}，键名与顺序固定（设计 §6.3）。 */
    private String basis(EvidenceAssessment assessment) {
        Map<String, String> facts = assessment.facts();
        if (facts.isEmpty()) {
            return NOT_COLLECTED;
        }
        List<String> ordered = new ArrayList<>();
        for (String key : List.of("hasIngest", "changedFileCount", "changedCountSource", "branchExists",
                "commitExists", "ownership", "ownershipBasis", "reportTreeVerified", "reportCommit",
                "ancestryState", "unmatched")) {
            String value = facts.get(key);
            if (value != null && !value.isBlank()) {
                ordered.add(key + "=" + value);
            }
        }
        return ordered.isEmpty() ? NOT_COLLECTED : String.join("; ", ordered);
    }

    /** 被验提交（全 sha）：写成 Excel 文本形式，避免 15 位后被科学计数法吞掉。 */
    private String codeCommitFull(EvidenceAssessment assessment) {
        String sha = assessment == null ? null : assessment.facts().get("codeCommit");
        if (sha == null || sha.isBlank()) {
            return NOT_REGISTERED;
        }
        return "=\"" + sha + "\"";
    }

    private String shortSha(EvidenceAssessment assessment) {
        String sha = assessment == null ? null : assessment.facts().get("codeCommit");
        if (sha == null || sha.isBlank()) {
            return NOT_REGISTERED;
        }
        return sha.length() <= 7 ? sha : sha.substring(0, 7);
    }

    private String branchFrom(EvidenceAssessment assessment) {
        return assessment == null ? null : assessment.facts().get("branchName");
    }

    private String reportCommit(EvidenceAssessment assessment) {
        String report = assessment == null ? null : assessment.facts().get("reportCommit");
        if (report != null && !report.isBlank()) {
            return "=\"" + report + "\"";
        }
        return UPLOAD_ONLY;
    }

    private String ingestedAt(EvidenceAssessment assessment) {
        String raw = assessment == null ? null : assessment.facts().get("ingestedAt");
        if (raw == null || raw.isBlank()) {
            return NO_REPORT;
        }
        try {
            return ISO.format(Instant.parse(raw).atZone(ZoneId.systemDefault()));
        } catch (RuntimeException e) {
            return raw;
        }
    }

    /**
     * 第 18 列：历史数据怎么标（不重算、不回填、不编等级）。
     */
    private String dataIntegrity(EvidenceAssessment assessment) {
        String source = assessment == null ? null : assessment.facts().get("changedCountSource");
        String tree = assessment == null ? null : assessment.facts().get("reportTreeVerified");
        boolean hasIngest = assessment != null && "true".equals(assessment.facts().get("hasIngest"));
        boolean hasVerify = assessment != null && assessment.facts().get("commitExists") != null;
        if (!hasIngest && !hasVerify) {
            // ①②③④（以及从没回查过的 ⑤）：根本没有证据链，不属"历史数据"
            return NO_EVIDENCE_CHAIN;
        }
        if (tree != null) {
            return HIST_COMPLETE;
        }
        if (hasIngest) {
            return HIST_NO_TREE;
        }
        if (ChangedCountSource.IMPLIED_BY_PASSED.name().equals(source)) {
            return HIST_IMPLIED_COUNT;
        }
        if (ChangedCountSource.MISSING.name().equals(source)) {
            return HIST_MISSING_COUNT;
        }
        return NO_EVIDENCE_CHAIN;
    }

    private String nz(String value, String placeholder) {
        return value == null || value.isBlank() ? placeholder : value;
    }

    // ---------- V41 追加的两列 ----------

    /**
     * 第 20 列：祖先关系。
     *
     * <p><b>三种「没有值」必须分开写</b>：</p>
     * <ul>
     *   <li>{@code 不适用} —— 该阶段根本没有报告通道（①②③④⑤），这一列在语义上不存在；</li>
     *   <li>{@code 未采集} —— 有报告通道，但这次没做过探测（E3 没成立 / V41 之前的行）；</li>
     *   <li>{@code 该平台不支持祖先关系查询} —— <b>探测了，平台答不出来</b>（GitLab）。</li>
     * </ul>
     * <p>第三种绝不能写成「未判定」：那是「这次没查到」，客户会去重试一件永远不会成功的事。</p>
     */
    private String ancestry(EvidenceAssessment assessment) {
        if (assessment == null) {
            return NOT_APPLICABLE;
        }
        // 直接用后端下发的那句（与界面卡片同一个来源）：导出件与界面各维护一份说法，
        // 迟早分叉，而这类分叉没人会发现——两边都"看起来对"。
        return nz(assessment.ancestryStatement(), NOT_COLLECTED);
    }

    /**
     * 第 21 列：为什么不是 E4。
     *
     * <p>与第 10 列（为什么不是上一档）不是一件事：一条 E2 行的「上一档」是 E3，
     * 从第 10 列只看得出「报告没绑定」，看不出「先后关系如何」。审计要问的往往是后者。</p>
     *
     * <p>文案全部取自 {@link EvidenceReasonCode.Blocker}（唯一真值），本类不另写一份。</p>
     */
    private String whyNotE4(EvidenceAssessment assessment) {
        if (assessment == null || !StageEvidenceSpec.of(assessment.stage()).usesReportFacts()) {
            return NO_REPORT_CHANNEL;
        }
        if (assessment.level() == EvidenceLevel.E4) {
            return AT_CAP;
        }
        if (assessment.level().ordinal() < EvidenceLevel.E3.ordinal()) {
            // E3 都没成立：这时候谈「为什么不是 E4」是无意义的，如实说清楚
            return NO_ORDERING_YET;
        }
        // 停在 E3：判定器给的 blocker 本来就在回答「为什么不是上一档」= 为什么不是 E4。
        // 直接用它，避免本类再写一份「按祖先关系查文案」的映射（那就是第二份真值）。
        if (assessment.nextLevelBlockerCode() != null
                && assessment.nextLevelBlockerCode().startsWith("E4_")) {
            return nz(assessment.nextLevelBlockerText(), NOT_COLLECTED);
        }
        return NOT_COLLECTED;
    }

    /** CSV 转义：含逗号/引号/换行时加引号，内部引号双写。 */
    private String escape(String value) {
        String v = value == null ? "" : value;
        if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }

    /** 供控制器生成文件名：需求编号（缺省用 id）。 */
    public String fileNameBase(Requirement requirement) {
        String code = requirement == null ? null : requirement.getCode();
        return code == null || code.isBlank() ? String.valueOf(requirement == null ? "requirement" : requirement.getId())
                : code.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /** 导出时用的「为什么不是上一档」：已达可达上限时统一写专用句。 */
    public static String normalizeBlocker(String blockerText) {
        if (blockerText == null || blockerText.isBlank()) {
            return NOT_APPLICABLE;
        }
        if (EvidenceReasonCode.Blocker.NONE.text().equals(blockerText)) {
            return AT_CAP;
        }
        if (EvidenceReasonCode.Blocker.E5_PLATFORM_DOES_NOT_EXECUTE.text().equals(blockerText)) {
            return NOT_IMPLEMENTED;
        }
        return blockerText;
    }
}
