package com.bank.aird.service.evidence;

import com.bank.aird.dto.evidence.EvidenceAssessment;
import com.bank.aird.dto.evidence.EvidenceFacts;
import com.bank.aird.enums.AncestryState;
import com.bank.aird.enums.ChangedCountSource;
import com.bank.aird.enums.EvidenceLevel;
import com.bank.aird.enums.EvidenceReasonCode;
import com.bank.aird.enums.IdentityAnchor;
import com.bank.aird.enums.MergedStageEnum;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 证据等级判定器：<b>纯函数</b>，输入事实、输出结论，不做任何 I/O。
 *
 * <p><b>为什么构造器里只允许有 spec 与身份锚判定器</b>：一旦这里注入 Repository 或 Git 客户端，
 * 「查一次等级」就可能触发一次外部调用；列表页 8 阶段 × N 需求 = 一次外部调用风暴（设计 §5.3）。
 * 现在这个类的依赖里没有 I/O 能力，是<b>编译期</b>就能看出来的保证。</p>
 *
 * <p><b>判定顺序自上而下（E5→E0）</b>，第一个全部成立者即结果；上一层失败的那条 reason 就是
 * 「为什么不是上一档」。缺任何事实 = 该档不成立 = 降一档，结构上不存在「缺数据取最高档」。</p>
 *
 * <p><b>三条不许走捷径的地方</b>（每条都有测试钉着）：</p>
 * <ol>
 *   <li>E2 <b>不许</b>用 {@code passed} 判：{@code passed} 的实际值是 {@code E2 ∧ A1}。
 *       只有「整数列为 null 且 passed=true」这一种情况可以<b>单向</b>借它推导（逻辑蕴含成立）；
 *       {@code passed=false} 推不出任何东西。</li>
 *   <li>E4 <b>不许</b>用 compare 的变更文件数判：compare 与方向无关。祖先关系只能来自
 *       {@link AncestryState}（GitHub 的 {@code status} 字段）。</li>
 *   <li>E3 <b>不许</b>只看「有 VERIFIED 报告」：上传通道的 {@code ownership=VERIFIED} 只证明
 *       「自述字段与平台记录的 commit 一致」，从没证明「这份字节存在于那个提交的树里」。</li>
 * </ol>
 */
@Component
public class EvidenceLevelResolver {

    private final IdentityAnchorResolver anchorResolver;

    public EvidenceLevelResolver(IdentityAnchorResolver anchorResolver) {
        this.anchorResolver = anchorResolver;
    }

    /**
     * 判定单个阶段。
     *
     * @param facts 事实篮子（null 视为「该阶段什么都没有」→ E0）
     * @return 判定结论（level 永不为 null；永不返回 E5；anchor 永不返回 A2）
     */
    public EvidenceAssessment assess(EvidenceFacts facts) {
        if (facts == null) {
            throw new IllegalArgumentException("facts 不能为 null（没有记录时请用 EvidenceFacts.empty）");
        }
        MergedStageEnum stage = facts.stage();
        StageEvidenceSpec spec = StageEvidenceSpec.of(stage);
        IdentityAnchorResolver.AnchorResult anchor = anchorResolver.resolve(facts);

        // ⑧ 是结论页：等级取 ⑥⑦ 的最低档（一份对得上、一份对不上时，页面不得写"已绑定"）
        if (spec.isDerivedFromDependencies()) {
            return assessDerived(facts, spec, anchor);
        }

        // 自上而下逐档试：第一个失败的档就是「为什么不是上一档」，也是本次的落点。
        // **不要**用「某档的 blocker 为 null」当"成立"的判据——那要求每一档都先算过；
        // 下面按顺序短路，每个分支都明确写出落点，读起来就是判定表本身。
        EvidenceReasonCode.Blocker e2Blocker = checkE2(facts);
        if (e2Blocker != null) {
            // 停在 E1（有产物）或 E0（连产物都没有）
            boolean product = Boolean.TRUE.equals(facts.productPresent());
            List<EvidenceReasonCode> codes = new ArrayList<>();
            if (product) {
                codes.add(EvidenceReasonCode.TEXT_ONLY);
                codes.add(reasonOf(e2Blocker));
                return build(facts, spec, EvidenceLevel.E1, anchor, codes, e2Blocker);
            }
            codes.add(EvidenceReasonCode.NO_RECORD);
            return build(facts, spec, EvidenceLevel.E0, anchor, codes, EvidenceReasonCode.Blocker.E1_NO_PRODUCT);
        }

        EvidenceReasonCode.Blocker e3Blocker = checkE3(facts);
        if (e3Blocker != null) {
            // 停在 E2；⑤ 的 E3_REPORT_ABSENT 由 build() 翻译成「已是本平台可达上限」
            return build(facts, spec, EvidenceLevel.E2, anchor, List.of(), e3Blocker);
        }

        EvidenceReasonCode.Blocker e4Blocker = checkE4(facts);
        if (e4Blocker != null) {
            return build(facts, spec, EvidenceLevel.E3, anchor, List.of(), e4Blocker);
        }
        // E4 成立：把两个 sha 一起写进理由。只给结论不给锚点，等于要求审计的人无条件相信平台。
        List<String> e4Reasons = new ArrayList<>();
        e4Reasons.add(EvidenceReasonCode.REPORT_DESCENDANT_OF_CODE.message(
                shortSha(facts.reportCommit()), shortSha(facts.codeCommit())));
        return build(facts, spec, EvidenceLevel.E4, anchor, List.of(), e4Reasons,
                EvidenceReasonCode.Blocker.NONE);
    }

    /**
     * 批量判定（页面/导出用）。
     *
     * @param factList 8 个阶段的事实（顺序不敏感）
     * @return 结论列表（保持入参顺序）
     */
    public List<EvidenceAssessment> assessAll(List<EvidenceFacts> factList) {
        List<EvidenceAssessment> out = new ArrayList<>();
        if (factList == null) {
            return out;
        }
        for (EvidenceFacts facts : factList) {
            out.add(assess(facts));
        }
        return out;
    }

    // ---------- 逐档检查：返回 null 表示该档成立，否则返回"为什么不是这一档" ----------

    /** E2：commit 真实存在 ∧ 变更文件数 &gt; 0（数必须来自整数列，或由 passed=true 单向推导）。 */
    private EvidenceReasonCode.Blocker checkE2(EvidenceFacts facts) {
        if (facts.verifyRecordId() == null) {
            return EvidenceReasonCode.Blocker.E2_NO_VERIFY_RECORD;
        }
        if (!Boolean.TRUE.equals(facts.commitExists())) {
            return EvidenceReasonCode.Blocker.E2_COMMIT_NOT_FOUND;
        }
        Integer count = facts.changedFileCount();
        if (count != null) {
            return count > 0 ? null : EvidenceReasonCode.Blocker.E2_NO_CHANGED_FILES;
        }
        // 历史行：只有 passed=true 可以单向推导（E2 ∧ A1 ⟹ E2）
        if (facts.changedCountSource() == ChangedCountSource.IMPLIED_BY_PASSED
                && Boolean.TRUE.equals(facts.passed())) {
            return null;
        }
        return EvidenceReasonCode.Blocker.E2_UNKNOWN_CHANGED_COUNT;
    }

    /** E3：E2 ∧ 代码树对账通过 ∧ 该树的 build-info 自述 commit == 被验 commit。 */
    private EvidenceReasonCode.Blocker checkE3(EvidenceFacts facts) {
        if (!StageEvidenceSpec.of(facts.stage()).usesReportFacts()) {
            // ⑤ 根本没有报告通道：停在 E2
            return EvidenceReasonCode.Blocker.E3_REPORT_ABSENT;
        }
        if (!facts.hasIngest()) {
            return EvidenceReasonCode.Blocker.E3_REPORT_ABSENT;
        }
        if (facts.ownership() != com.bank.aird.entity.TestReportIngest.Ownership.VERIFIED) {
            return EvidenceReasonCode.Blocker.E3_REPORT_OWNERSHIP_UNTRUSTED;
        }
        if (Boolean.TRUE.equals(facts.reportTreeVerified())) {
            // 树对账通过，但还要看树里 build-info 声明的 commit 是否指向被验 commit。
            //
            // 这一步**不是同义反复**：report_commit 可以是上传方声明的「报告所在提交」（CI 把报告作为
            // 额外一个提交放进仓库），它与代码提交是两个不同的提交。那棵树里的 build-info 必须指回
            // 代码提交，否则「这份报告是这段代码产出的」就没有依据。
            //
            // 比对用**前缀容错**（与归属校验同一口径）：短 sha 与全 sha 指的是同一个提交，
            // 用 equals 比会把它判成「指向了别的提交」——那是拿格式差异当成事实差异。
            String buildInfoCommit = facts.buildInfoCommit();
            String codeCommit = facts.codeCommit();
            if (buildInfoCommit == null || codeCommit == null || !sameCommit(buildInfoCommit, codeCommit)) {
                return EvidenceReasonCode.Blocker.E3_BUILD_INFO_COMMIT_MISMATCH;
            }
            return null;
        }
        if (Boolean.FALSE.equals(facts.reportTreeVerified())) {
            // 明确没通过：区分「没找到」「没按约定路径提交」「内容不一致」「没读到」「声明的提交读不到」——
            // 五者对用户的下一步动作完全不同（查流水线 / 改 CI 输出目录 / 查构建缓存 / 重试 / 修声明），
            // 压成一句「未通过」等于什么都没说。状态码由 ReportTreeVerifier 写在说明的前缀里。
            String note = facts.reportTreeNote() == null ? "" : facts.reportTreeNote();
            if (note.contains("DECLARED_UNREADABLE")) {
                // 必须排在 READ_FAILED 之前：这一态是「声明本身有问题」，不是「这次没读到」。
                return EvidenceReasonCode.Blocker.E3_DECLARED_REPORT_COMMIT_UNREADABLE;
            }
            if (note.contains("READ_FAILED")) {
                return EvidenceReasonCode.Blocker.E3_TREE_READ_FAILED;
            }
            if (note.contains("PATH_NOT_CONVENTIONAL")) {
                // 必须排在 MISMATCH 之前：这一态的意思是「平台根本没在约定目录里看到它」，
                // 而不是「看到了但不一样」。
                return EvidenceReasonCode.Blocker.E3_REPORT_PATH_NOT_CONVENTIONAL;
            }
            if (note.contains("MISMATCH")) {
                return EvidenceReasonCode.Blocker.E3_TREE_MISMATCH;
            }
            return EvidenceReasonCode.Blocker.E3_TREE_NOT_FOUND;
        }
        // null = 上传通道，从未做过树对账
        return EvidenceReasonCode.Blocker.E3_REPORT_UPLOAD_ONLY;
    }

    /** E4：E3 ∧ report_commit ≠ code_commit ∧ 祖先关系为「严格后代」。 */
    private EvidenceReasonCode.Blocker checkE4(EvidenceFacts facts) {
        if (!StageEvidenceSpec.of(facts.stage()).usesReportFacts()) {
            return EvidenceReasonCode.Blocker.E4_ANCESTRY_UNSUPPORTED_PLATFORM;
        }
        String reportCommit = facts.reportCommit();
        String codeCommit = facts.codeCommit();
        if (reportCommit == null) {
            // 连报告所在提交都不知道（上传通道），谈不上先后
            return EvidenceReasonCode.Blocker.E4_ANCESTRY_UNKNOWN;
        }
        if (codeCommit != null && reportCommit.equalsIgnoreCase(codeCommit)) {
            return EvidenceReasonCode.Blocker.E4_SAME_COMMIT;
        }
        AncestryState ancestry = facts.ancestryState() == null ? AncestryState.UNKNOWN : facts.ancestryState();
        return switch (ancestry) {
            case DESCENDANT -> null;
            case UNSUPPORTED -> EvidenceReasonCode.Blocker.E4_ANCESTRY_UNSUPPORTED_PLATFORM;
            case SAME_COMMIT -> EvidenceReasonCode.Blocker.E4_SAME_COMMIT;
            case NOT_DESCENDANT -> EvidenceReasonCode.Blocker.E4_ANCESTRY_NOT_DESCENDANT;
            case UNKNOWN -> EvidenceReasonCode.Blocker.E4_ANCESTRY_UNKNOWN;
        };
    }

    // ---------- 组装 ----------

    /**
     * ⑧：取 ⑥⑦ 的最低档。
     *
     * <p>没有依赖评估（调用方没给 ⑥⑦）时按 E1 处理并写明——⑧ 是结论页，本身不产生证据，
     * 缺 ⑥⑦ 就无从判断，不能默认成"高"。</p>
     */
    private EvidenceAssessment assessDerived(EvidenceFacts facts, StageEvidenceSpec spec,
                                             IdentityAnchorResolver.AnchorResult anchor) {
        List<EvidenceAssessment> deps = facts.dependsOn() == null ? List.of() : facts.dependsOn();
        // ⑥⑦ 都没有报告 → ⑧ 是"只有结论、没有证据"的一页 → E1（设计 §3.5.4）。
        // ⑧ 本身不产生新证据：它的等级只能来自下游两份报告，没有报告就没有可绑定的东西。
        boolean anyReport = deps.stream().anyMatch(d -> "true".equals(d.facts().get("hasIngest")));
        if (deps.isEmpty() || !anyReport) {
            List<EvidenceReasonCode> codes = List.of(EvidenceReasonCode.TEXT_ONLY);
            return build(facts, spec, EvidenceLevel.E1, anchor, codes,
                    EvidenceReasonCode.Blocker.E3_REPORT_ABSENT);
        }
        EvidenceLevel lowest = EvidenceLevel.E5;
        EvidenceAssessment weakest = null;
        for (EvidenceAssessment dep : deps) {
            if (dep.level().ordinal() < lowest.ordinal()) {
                lowest = dep.level();
                weakest = dep;
            }
        }
        List<String> extra = List.of("本页结论取自 " + deps.stream()
                .map(d -> d.stage().getLabel() + " " + d.level().name())
                .reduce((a, b) -> a + " / " + b).orElse("-") + "，按最低一档呈现");
        List<EvidenceReasonCode> depCodes = new ArrayList<>(
                weakest == null ? List.of() : weakest.reasonCodes());
        depCodes.addAll(anchor.codes());
        return new EvidenceAssessment(facts.stage(), lowest, anchor.anchor(),
                depCodes,
                merge(merge(weakest == null ? List.of() : weakest.reasons(), anchor.reasons()), extra),
                EvidenceReasonCode.levelStatement(lowest, facts.changedFileCount()),
                anchor.statement(facts),
                weakest == null ? EvidenceReasonCode.Blocker.NONE.name() : weakest.nextLevelBlockerCode(),
                weakest == null ? EvidenceReasonCode.Blocker.NONE.text() : weakest.nextLevelBlockerText(),
                factsOf(facts),
                ancestryStatement(facts));
    }

    private List<String> merge(List<String> base, List<String> extra) {
        List<String> all = new ArrayList<>(base);
        all.addAll(extra);
        return all;
    }

    private EvidenceAssessment build(EvidenceFacts facts, StageEvidenceSpec spec, EvidenceLevel level,
                                     IdentityAnchorResolver.AnchorResult anchor,
                                     List<EvidenceReasonCode> levelCodes,
                                     EvidenceReasonCode.Blocker blocker) {
        return build(facts, spec, level, anchor, levelCodes, List.of(), blocker);
    }

    /**
     * 组装结论。
     *
     * @param extraReasons 已经在别处填好参数的额外说明（如 E4 的两个 sha）——这类文案同样只有
     *                     一份真值（在 {@link EvidenceReasonCode} 里），这里只负责排序与拼接
     */
    private EvidenceAssessment build(EvidenceFacts facts, StageEvidenceSpec spec, EvidenceLevel level,
                                     IdentityAnchorResolver.AnchorResult anchor,
                                     List<EvidenceReasonCode> levelCodes,
                                     List<String> extraReasons,
                                     EvidenceReasonCode.Blocker blocker) {
        // 等级侧理由在前、身份侧在后：先回答「证据到哪一步」，再回答「提交人是谁」。
        // 两侧都进同一个列表，是因为界面/导出件只有一列「理由」——分开传会让前端自己拼顺序。
        List<EvidenceReasonCode> codes = new ArrayList<>(levelCodes);
        codes.addAll(anchor.codes());
        List<String> reasons = new ArrayList<>();
        for (EvidenceReasonCode code : levelCodes) {
            reasons.add(code.message());
        }
        reasons.addAll(extraReasons);
        reasons.addAll(anchor.reasons());
        // 达成 E1/E0 时补一句身份侧说明，避免"为什么不是上一档"与身份混在一起看不出层次
        EvidenceReasonCode.Blocker effectiveBlocker = blocker;
        if (level == EvidenceLevel.E2
                && effectiveBlocker == EvidenceReasonCode.Blocker.E3_REPORT_ABSENT
                && !spec.usesReportFacts()) {
            // ⑤ 本来就到不了 E3（根本没有报告通道）：这是能力上限，不是缺陷。
            // ⑥⑦ 不能这么写——它们是「没收到报告」，补传一份就能上行，说成"上限"会让人放弃补料。
            effectiveBlocker = EvidenceReasonCode.Blocker.NONE;
        }
        return new EvidenceAssessment(facts.stage(), level, anchor.anchor(), codes, reasons,
                EvidenceReasonCode.levelStatement(level, facts.changedFileCount()),
                anchor.statement(facts),
                effectiveBlocker.name(), blockerText(effectiveBlocker),
                factsOf(facts),
                ancestryStatement(facts));
    }

    /**
     * 祖先关系的成品文案（V41）。
     *
     * <p>三种「没有值」分开说，因为下一步动作不同：</p>
     * <ul>
     *   <li>该阶段没有报告通道 → {@link AncestryState#NOT_APPLICABLE}（语义上不存在）；</li>
     *   <li>有报告通道但没探测 → {@link AncestryState#NOT_COLLECTED}（可以去补 E3）；</li>
     *   <li>探测了、平台答不出来 → {@link AncestryState#UNSUPPORTED} 的标签
     *       （<b>不能写成「未判定」</b>，那是「这次没查到」）。</li>
     * </ul>
     *
     * @param facts 事实篮子
     * @return 成品文案（永不为空）
     */
    private static String ancestryStatement(EvidenceFacts facts) {
        if (!StageEvidenceSpec.of(facts.stage()).usesReportFacts()) {
            return AncestryState.NOT_APPLICABLE;
        }
        AncestryState state = facts.ancestryState();
        return state == null ? AncestryState.NOT_COLLECTED : state.getLabel();
    }

    /**
     * blocker 的成品文案。
     *
     * <p><b>为什么要过这一道</b>：{@code E4_ANCESTRY_UNKNOWN} 这类文案带一个 {@code %s} 占位符。
     * 直接 {@code message()} 会把 {@code %s} 原样印到界面和导出件上——用户看到的是
     * 「未能判定提交先后关系（原因：%s）」。占位符是模板语法，不是给人看的内容。</p>
     *
     * @param blocker blocker
     * @return 成品文案（不留占位符）
     */
    private static String blockerText(EvidenceReasonCode.Blocker blocker) {
        String text = blocker.text();
        return text.contains("%s") ? blocker.message("未取得可判定的状态") : text;
    }

    /** 把 blocker 映射回一条 reason code（E1 时用它说明"为什么停在自述"）。 */
    private EvidenceReasonCode reasonOf(EvidenceReasonCode.Blocker blocker) {
        return switch (blocker) {
            case E2_COMMIT_NOT_FOUND -> EvidenceReasonCode.COMMIT_NOT_FOUND;
            case E2_NO_CHANGED_FILES -> EvidenceReasonCode.NO_CHANGED_FILES;
            case E2_UNKNOWN_CHANGED_COUNT -> EvidenceReasonCode.CHANGED_COUNT_UNKNOWN;
            default -> EvidenceReasonCode.TEXT_ONLY;
        };
    }

    /**
     * 事实快照（导出件「判定依据」列）。键名固定、顺序固定（设计 §6.3）。
     *
     * <p>只放**已采集到**的键：把 null 写成 "null" 会让导出件出现一堆假值；
     * 缺什么由导出层的占位词（未采集/不适用/未登记）负责说清。</p>
     */
    private Map<String, String> factsOf(EvidenceFacts facts) {
        Map<String, String> map = new LinkedHashMap<>();
        // hasIngest 必现：⑧ 用它与「没有报告」区分，导出件里也能一眼看出这一阶段有没有收到过报告
        map.put("hasIngest", facts.hasIngest() ? "true" : "false");
        put(map, "changedFileCount", facts.changedFileCount());
        put(map, "changedCountSource", facts.changedCountSource());
        put(map, "branchExists", facts.branchExists());
        put(map, "commitExists", facts.commitExists());
        put(map, "ownership", facts.ownership());
        put(map, "ownershipBasis", facts.ownershipBasis());
        put(map, "reportTreeVerified", facts.reportTreeVerified());
        put(map, "reportCommit", facts.reportCommit());
        put(map, "ancestryState", facts.ancestryState());
        // 导出件（第 12/14/15/17 列）与界面都要读这四个，所以它们也是 facts 的一部分：
        // 差额：**无值也要发射**（写"未采集"）。省略这个键等于告诉读者"没有差额"，
        // 而"没采集"和"没有"是两件事——这条规矩本仓已经用四次代价学过。
        map.put("unmatched", facts.unmatchedState() == null ? "未采集"
                : facts.unmatchedState() + "/" + (facts.unmatchedCount() == null ? "—" : facts.unmatchedCount()));
        put(map, "codeCommit", facts.codeCommit());
        put(map, "branchName", facts.branchName());
        put(map, "authorEmail", facts.authorEmail());
        put(map, "ingestedAt", facts.ingestedAt() == null ? null : facts.ingestedAt().toString());
        return map;
    }

    private void put(Map<String, String> map, String key, Object value) {
        if (value != null) {
            map.put(key, String.valueOf(value));
        }
    }

    /** sha 前 7 位（文案里用；空返回「空」而不是 "null"）。 */
    private static String shortSha(String sha) {
        if (sha == null || sha.isBlank()) {
            return "空";
        }
        String s = sha.trim();
        return s.length() <= 7 ? s : s.substring(0, 7);
    }

    /**
     * 两个 sha 是否指同一个提交（前缀容错，与 {@code TestReportIngestService.sameCommit} 同一口径）。
     *
     * <p>短 sha 与全 sha 是同一个提交的两种写法。用 {@code equals} 比会把格式差异当成事实差异，
     * 于是一条完全正确的报告会被判成「build-info 指向了别的提交」。</p>
     */
    private static boolean sameCommit(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        String x = a.trim().toLowerCase(Locale.ROOT);
        String y = b.trim().toLowerCase(Locale.ROOT);
        if (x.isEmpty() || y.isEmpty()) {
            return false;
        }
        int n = Math.min(Math.min(x.length(), y.length()), 40);
        if (n < 7) {
            return x.equals(y);
        }
        return x.regionMatches(0, y, 0, n);
    }
}
