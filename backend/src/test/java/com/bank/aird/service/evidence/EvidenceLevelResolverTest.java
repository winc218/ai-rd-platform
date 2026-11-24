package com.bank.aird.service.evidence;

import com.bank.aird.dto.evidence.EvidenceAssessment;
import com.bank.aird.dto.evidence.EvidenceFacts;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.AncestryState;
import com.bank.aird.enums.ChangedCountSource;
import com.bank.aird.enums.EvidenceLevel;
import com.bank.aird.enums.EvidenceReasonCode;
import com.bank.aird.enums.IdentityAnchor;
import com.bank.aird.enums.MergedStageEnum;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T02 判定引擎：证据等级 + 身份锚（纯函数，无 Spring、无 I/O）。
 *
 * <p><b>这个测试类的价值在于"把三条捷径钉死"</b>：</p>
 * <ol>
 *   <li>E2 不许用 {@code passed} 判——{@code passed} 的值是 {@code E2 ∧ A1}；</li>
 *   <li>E4 不许用 compare 的变更文件数判——compare 与方向无关；</li>
 *   <li>E3 不许只看「有 VERIFIED 报告」——那证明的是自述字段一致，不是字节在树里。</li>
 * </ol>
 * <p>每条捷径都对应一条"反向断言"：故意构造让捷径能通过的输入，断言等级**不**上当。</p>
 */
class EvidenceLevelResolverTest {

    private final EvidenceLevelResolver resolver = new EvidenceLevelResolver(new IdentityAnchorResolver());

    /** 事实构造器（record 有 36 个分量，手写太容易错位；测试里统一走它）。 */
    private static final class FactsBuilder {
        private MergedStageEnum stage = MergedStageEnum.UNIT_TEST_VERIFY;
        private Long requirementId = 1L;
        private Long repoId = 10L;
        private String provider = "GITLAB";
        private String branchName = "feature/REQ-1";
        private String codeCommit = "code1111";
        private Long verifyRecordId = 900L;
        private Instant verifyTime = Instant.parse("2026-11-24T10:00:00Z");
        private Boolean branchExists = Boolean.TRUE;
        private Boolean commitExists = Boolean.TRUE;
        private String headCommit = "code1111";
        private Integer changedFileCount = 6;
        private ChangedCountSource changedCountSource = ChangedCountSource.COLUMN;
        private Boolean passed = Boolean.TRUE;
        private String authorName = "张开发";
        private String authorEmail = "zhang@abc-bank.com";
        private Boolean identityMatched = Boolean.TRUE;
        private String identityMismatchReason;
        private Long ingestId;
        private MergedStageEnum ingestStage;
        private Instant ingestedAt;
        private String declaredCommit;
        private String buildInfoCommit;
        private TestReportIngest.Ownership ownership;
        private TestReportIngest.Basis ownershipBasis;
        private TestReportIngest.ReceiptState receiptState;
        private String reportCommit;
        private Boolean reportTreeVerified;
        private String reportTreeNote;
        private AncestryState ancestryState;
        private Boolean productPresent = Boolean.TRUE;
        private List<EvidenceAssessment> dependsOn = List.of();

        FactsBuilder stage(MergedStageEnum v) { this.stage = v; this.ingestStage = v; return this; }
        FactsBuilder changedCount(Integer v) { this.changedFileCount = v; return this; }
        FactsBuilder changedSource(ChangedCountSource v) { this.changedCountSource = v; return this; }
        FactsBuilder passed(Boolean v) { this.passed = v; return this; }
        FactsBuilder commitExists(Boolean v) { this.commitExists = v; return this; }
        FactsBuilder identity(Boolean matched, String reason) {
            this.identityMatched = matched;
            this.identityMismatchReason = reason;
            return this;
        }
        FactsBuilder verifyRecord(Long id) { this.verifyRecordId = id; return this; }
        FactsBuilder report() {
            this.ingestId = 700L;
            this.ingestedAt = Instant.parse("2026-11-24T11:00:00Z");
            this.ownership = TestReportIngest.Ownership.VERIFIED;
            this.ownershipBasis = TestReportIngest.Basis.PLATFORM;
            this.receiptState = TestReportIngest.ReceiptState.PASS;
            this.buildInfoCommit = "code1111";
            this.declaredCommit = "code1111";
            return this;
        }
        FactsBuilder tree(Boolean verified, String note) { this.reportTreeVerified = verified; this.reportTreeNote = note; return this; }
        FactsBuilder reportCommit(String v) { this.reportCommit = v; return this; }
        FactsBuilder ancestry(AncestryState v) { this.ancestryState = v; return this; }
        FactsBuilder provider(String v) { this.provider = v; return this; }
        FactsBuilder product(Boolean v) { this.productPresent = v; return this; }
        FactsBuilder dependsOn(List<EvidenceAssessment> v) { this.dependsOn = v; return this; }
        FactsBuilder codeCommit(String v) { this.codeCommit = v; return this; }
        FactsBuilder ownership(TestReportIngest.Ownership v) { this.ownership = v; return this; }

        EvidenceFacts build() {
            return new EvidenceFacts(stage, requirementId, repoId, provider, branchName, codeCommit,
                    "main", "base1111", verifyRecordId, verifyTime, branchExists, commitExists, headCommit,
                    changedFileCount, changedCountSource, passed, authorName, authorEmail, identityMatched,
                    identityMismatchReason, ingestId, ingestStage, ingestedAt, declaredCommit, buildInfoCommit,
                    ownership, ownershipBasis, receiptState, reportCommit, reportTreeVerified,
                    null, reportTreeNote, ancestryState, null, productPresent, dependsOn,
                    null, null);
        }
    }

    private FactsBuilder base() {
        return new FactsBuilder();
    }

    // ---------- 判据②：E2 的四种来源状态 ----------

    @Test
    @DisplayName("判据② changedFileCount=6 → E2")
    void changedCountSixIsE2() {
        EvidenceAssessment a = resolver.assess(base().changedCount(6).build());
        assertEquals(EvidenceLevel.E2, a.level());
        assertTrue(a.levelStatement().contains("6"), "文案要带数：" + a.levelStatement());
    }

    @Test
    @DisplayName("判据② changedFileCount=0 → E1 + NO_CHANGED_FILES（不是 E2）")
    void changedCountZeroIsE1() {
        EvidenceAssessment a = resolver.assess(base().changedCount(0).build());
        assertEquals(EvidenceLevel.E1, a.level());
        assertTrue(a.reasonCodes().contains(EvidenceReasonCode.NO_CHANGED_FILES),
                "要说清是「确实没变更」：" + a.reasonCodes());
        assertEquals(EvidenceReasonCode.Blocker.E2_NO_CHANGED_FILES.name(), a.nextLevelBlockerCode());
    }

    @Test
    @DisplayName("判据② 列=null 且 passed=true → E2 + IMPLIED_BY_PASSED（历史行单向推导）")
    void impliedByPassedIsE2() {
        EvidenceAssessment a = resolver.assess(base().changedCount(null)
                .changedSource(ChangedCountSource.IMPLIED_BY_PASSED).passed(Boolean.TRUE).build());
        assertEquals(EvidenceLevel.E2, a.level());
        assertEquals("IMPLIED_BY_PASSED", a.facts().get("changedCountSource"),
                "导出件必须能看出这个数是推出来的：" + a.facts());
        assertFalse(a.levelStatement().contains("?") || a.levelStatement().contains("null"),
                "推导出来的数不许编一个具体值：" + a.levelStatement());
    }

    @Test
    @DisplayName("判据②/③ 列=null 且 passed=false → E1 + CHANGED_COUNT_UNKNOWN，不落 E0")
    void unknownChangedCountIsE1NotE0() {
        EvidenceAssessment a = resolver.assess(base().changedCount(null)
                .changedSource(ChangedCountSource.MISSING).passed(Boolean.FALSE).build());
        assertEquals(EvidenceLevel.E1, a.level(), "有产物、只是数不知道 → E1（不是 E0「什么都没有」）");
        assertTrue(a.reasonCodes().contains(EvidenceReasonCode.CHANGED_COUNT_UNKNOWN));
        assertEquals("E2_UNKNOWN_CHANGED_COUNT", a.nextLevelBlockerCode(),
                "「为什么不是上一档」要精确到这一条：" + a.nextLevelBlockerCode());
    }

    @Test
    @DisplayName("判据③ 列=null 且 passed=null（老数据）→ E1 + E2_UNKNOWN_CHANGED_COUNT")
    void nullEverythingIsStillE1() {
        EvidenceAssessment a = resolver.assess(base().changedCount(null)
                .changedSource(ChangedCountSource.MISSING).passed(null).build());
        assertEquals(EvidenceLevel.E1, a.level());
        assertEquals("E2_UNKNOWN_CHANGED_COUNT", a.nextLevelBlockerCode());
    }

    @Test
    @DisplayName("没有回查记录 → E1（有任务产物）且 blocker=E2_NO_VERIFY_RECORD")
    void noVerifyRecordIsE1() {
        EvidenceAssessment a = resolver.assess(base().verifyRecord(null).commitExists(null)
                .changedCount(null).changedSource(ChangedCountSource.MISSING).passed(null).build());
        assertEquals(EvidenceLevel.E1, a.level());
        assertEquals("E2_NO_VERIFY_RECORD", a.nextLevelBlockerCode());
    }

    @Test
    @DisplayName("commit 不存在 → E1 + COMMIT_NOT_FOUND")
    void commitMissingIsE1() {
        EvidenceAssessment a = resolver.assess(base().commitExists(Boolean.FALSE).build());
        assertEquals(EvidenceLevel.E1, a.level());
        assertTrue(a.reasonCodes().contains(EvidenceReasonCode.COMMIT_NOT_FOUND));
    }

    // ---------- 判据④：①②③④ 恒 E1/E0 ----------

    @Test
    @DisplayName("判据④ ①②③④：有产物 → E1，无产物 → E0")
    void textStagesAreE1OrE0() {
        for (MergedStageEnum stage : List.of(MergedStageEnum.REQUIREMENT_REVIEW, MergedStageEnum.SPEC_GENERATE,
                MergedStageEnum.SPEC_REVIEW, MergedStageEnum.FEATURE_STORY)) {
            EvidenceAssessment withProduct = resolver.assess(base().stage(stage)
                    .verifyRecord(null).commitExists(null).changedCount(null)
                    .changedSource(ChangedCountSource.MISSING).product(Boolean.TRUE).build());
            assertEquals(EvidenceLevel.E1, withProduct.level(), stage + " 有产物应 E1");

            EvidenceAssessment withoutProduct = resolver.assess(base().stage(stage)
                    .verifyRecord(null).commitExists(null).changedCount(null)
                    .changedSource(ChangedCountSource.MISSING).product(Boolean.FALSE).build());
            assertEquals(EvidenceLevel.E0, withoutProduct.level(), stage + " 无产物应 E0");
            assertTrue(withoutProduct.reasonCodes().contains(EvidenceReasonCode.NO_RECORD));
        }
    }

    // ---------- 判据⑦：永不 E5 / 永不 A2 ----------

    @Test
    @DisplayName("判据⑦ 任何输入组合下 level != E5 且 anchor != A2（穷举组合）")
    void neverE5NorA2() {
        List<Boolean> tris = java.util.Arrays.asList(Boolean.TRUE, Boolean.FALSE, null); // List.of 不接受 null
        List<Integer> counts = new ArrayList<>(List.of(0, 6));
        counts.add(null);
        List<EvidenceLevel> levels = new ArrayList<>();
        for (MergedStageEnum stage : MergedStageEnum.values()) {
            for (Boolean commitExists : tris) {
                for (Integer count : counts) {
                    for (Boolean passed : tris) {
                        for (Boolean product : List.of(Boolean.TRUE, Boolean.FALSE)) {
                        for (Boolean matched : tris) {
                            EvidenceAssessment a = resolver.assess(base().stage(stage)
                                    .commitExists(commitExists).changedCount(count)
                                    .changedSource(count == null ? ChangedCountSource.MISSING : ChangedCountSource.COLUMN)
                                    .passed(passed).product(product)
                                    .identity(matched, matched == null ? null : "实际：a，应为：b")
                                    .build());
                            levels.add(a.level());
                            assertNotEquals(EvidenceLevel.E5, a.level(), "E5 本期必须不可达");
                            assertNotEquals(IdentityAnchor.A2, a.anchor(), "A2 本期必须不可达");
                        }
                        }
                    }
                }
            }
        }
        assertTrue(levels.contains(EvidenceLevel.E0) && levels.contains(EvidenceLevel.E1)
                        && levels.contains(EvidenceLevel.E2),
                "这组穷举至少要覆盖到 E0/E1/E2 三种结果，否则等于没测");
    }

    // ---------- 判据⑧⑨：身份锚 ----------

    @Test
    @DisplayName("判据⑧ identity_matched=false → A0 且含 AUTHOR_EMAIL_MISMATCH（不得被中性化）")
    void mismatchStaysRed() {
        EvidenceAssessment a = resolver.assess(base()
                .identity(Boolean.FALSE, "实际：hacker@evil.com，应为：zhang@abc-bank.com").build());
        assertEquals(IdentityAnchor.A0, a.anchor());
        assertTrue(a.reasonCodes().contains(EvidenceReasonCode.AUTHOR_EMAIL_MISMATCH));
        assertTrue(a.isAuthorMismatch(), "界面要能据此判红：" + a.anchorStatement());
        assertTrue(a.reasons().stream().anyMatch(r -> r.contains("hacker@evil.com")),
                "原因要带实际邮箱：" + a.reasons());
    }

    @Test
    @DisplayName("判据⑨ identity_matched=null 且 passed=false → 文案不含「不一致」，含 VERIFY_NOT_PASSED")
    void notVerifiedIsNotMismatch() {
        EvidenceAssessment a = resolver.assess(base().passed(Boolean.FALSE).commitExists(Boolean.FALSE)
                .identity(null, null).build());
        assertEquals(IdentityAnchor.A0, a.anchor());
        assertTrue(a.reasonCodes().contains(EvidenceReasonCode.VERIFY_NOT_PASSED));
        assertTrue(a.anchorStatement().contains("未验证") || a.anchorStatement().contains("未知"),
                "没做校验时只能写「未验证/未知」：" + a.anchorStatement());
        assertFalse(a.isAuthorMismatch(),
                "必须与「自述不一致」区分开（后者才是真问题、才判红）：" + a.reasons());
        assertTrue(a.reasons().stream().anyMatch(r -> r.contains("未做作者一致性校验")),
                "理由要说清是「根本没做校验」：" + a.reasons());
        assertFalse(a.reasons().stream().anyMatch(r -> r.startsWith("提交作者自述不一致")),
                "不许把它写成「自述不一致」：" + a.reasons());
    }

    @Test
    @DisplayName("A1 的文案必须带「自述」，且 anchorStatement 里带得上作者信息")
    void a1SaysSelfDeclared() {
        EvidenceAssessment a = resolver.assess(base().build());
        assertEquals(IdentityAnchor.A1, a.anchor());
        assertTrue(a.anchorStatement().contains("自述"), a.anchorStatement());
        assertTrue(a.anchorStatement().contains("zhang@abc-bank.com")
                        || a.anchorStatement().contains("张开发"), "要带上自述人：" + a.anchorStatement());
    }

    // ---------- 三条"捷径"的反向断言 ----------

    @Test
    @DisplayName("反向①：passed=true 但列里有 0 → 仍是 E1（passed 不许当 E2 判据）")
    void passedTrueDoesNotOverrideZeroCount() {
        EvidenceAssessment a = resolver.assess(base().changedCount(0).passed(Boolean.TRUE).build());
        assertEquals(EvidenceLevel.E1, a.level(),
                "passed=true 只说明 E2∧A1 曾经成立过；列里有 0 就必须按 0 判");
    }

    @Test
    @DisplayName("反向②：100 个 changedFiles + ancestry=UNKNOWN → 停在 E2/E3，绝不 E4")
    void changedFilesCannotProveAncestry() {
        EvidenceAssessment a = resolver.assess(base().report().tree(Boolean.TRUE, null)
                .reportCommit("report2222").ancestry(AncestryState.UNKNOWN).changedCount(100).build());
        assertNotEquals(EvidenceLevel.E4, a.level(),
                "compare 与方向无关：changedFiles 再多也证明不了先后（设计 §4.2 禁止 1）");
        assertEquals(EvidenceLevel.E3, a.level());
        assertEquals("E4_ANCESTRY_UNKNOWN", a.nextLevelBlockerCode());
        assertFalse(a.nextLevelBlockerText().contains("报告在先"),
                "UNKNOWN 不是「报告在先」：" + a.nextLevelBlockerText());
    }

    @Test
    @DisplayName("反向③：只有 ownership=VERIFIED、没有树对账 → 停在 E2（上传通道上限）")
    void verifiedOwnershipAloneIsNotE3() {
        EvidenceAssessment a = resolver.assess(base().report().build());
        assertEquals(EvidenceLevel.E2, a.level(),
                "ownership=VERIFIED 只证明「自述字段和平台记录的 commit 一致」，不是 E3");
        assertEquals("E3_REPORT_UPLOAD_ONLY", a.nextLevelBlockerCode());
        assertTrue(a.nextLevelBlockerText().contains("上传通道"), a.nextLevelBlockerText());
    }

    // ---------- E3 / E4 正路（用纯事实，先钉判定结构） ----------

    @Test
    @DisplayName("E3 成立：树对账通过 + build-info commit == 被验 commit → E3")
    void treeBindingIsE3() {
        EvidenceAssessment a = resolver.assess(base().report().tree(Boolean.TRUE, null).build());
        assertEquals(EvidenceLevel.E3, a.level(), a.nextLevelBlockerText());
        assertEquals(EvidenceReasonCode.levelStatement(EvidenceLevel.E3, 6), a.levelStatement());
    }

    @Test
    @DisplayName("E4 成立：E3 ∧ reportCommit≠codeCommit ∧ DESCENDANT → E4")
    void strictDescendantIsE4() {
        EvidenceAssessment a = resolver.assess(base().report().tree(Boolean.TRUE, null)
                .reportCommit("report2222").ancestry(AncestryState.DESCENDANT).build());
        assertEquals(EvidenceLevel.E4, a.level(), a.nextLevelBlockerText());
    }

    @Test
    @DisplayName("E4 不成立：GitLab UNSUPPORTED → E3 + 理由写明平台不支持")
    void gitlabHasNoAncestry() {
        EvidenceAssessment a = resolver.assess(base().provider("GITLAB").report().tree(Boolean.TRUE, null)
                .reportCommit("report2222").ancestry(AncestryState.UNSUPPORTED).build());
        assertEquals(EvidenceLevel.E3, a.level());
        assertEquals("E4_ANCESTRY_UNSUPPORTED_PLATFORM", a.nextLevelBlockerCode());
    }

    @Test
    @DisplayName("E4 不成立：reportCommit == codeCommit → SAME_COMMIT，停在 E3")
    void sameCommitStopsAtE3() {
        EvidenceAssessment a = resolver.assess(base().report().tree(Boolean.TRUE, null)
                .reportCommit("code1111").ancestry(AncestryState.SAME_COMMIT).build());
        assertEquals(EvidenceLevel.E3, a.level());
        assertEquals("E4_SAME_COMMIT", a.nextLevelBlockerCode());
    }

    // ---------- ⑧：取 min ----------

    @Test
    @DisplayName("⑧ 取 ⑥⑦ 的最低档；并写明「按最低一档呈现」")
    void testReportTakesMin() {
        EvidenceAssessment six = resolver.assess(base().stage(MergedStageEnum.UNIT_TEST_VERIFY)
                .report().tree(Boolean.TRUE, null).build());
        EvidenceAssessment seven = resolver.assess(base().stage(MergedStageEnum.API_CASE_TEST)
                .report().tree(Boolean.FALSE, "REPORT_TREE_NOT_FOUND").build());
        assertEquals(EvidenceLevel.E3, six.level());
        assertEquals(EvidenceLevel.E2, seven.level());

        EvidenceAssessment eight = resolver.assess(base().stage(MergedStageEnum.TEST_REPORT)
                .dependsOn(List.of(six, seven)).build());
        assertEquals(EvidenceLevel.E2, eight.level(), "一份对得上、一份对不上时，不得写「已绑定」");
        assertTrue(eight.reasons().stream().anyMatch(r -> r.contains("按最低一档呈现")),
                "理由里要说明取的是最低档：" + eight.reasons());
    }

    @Test
    @DisplayName("⑧ 没有 ⑥⑦ 依赖时按 E1 处理并写明（不得默认成高）")
    void testReportWithoutDependenciesIsE1() {
        EvidenceAssessment eight = resolver.assess(base().stage(MergedStageEnum.TEST_REPORT)
                .dependsOn(List.of()).build());
        assertEquals(EvidenceLevel.E1, eight.level());
    }

    // ---------- 事实快照 ----------

    @Test
    @DisplayName("facts 快照：changedCountSource 必现（区分查出来的与推出来的）")
    void factsAlwaysCarryChangedCountSource() {
        EvidenceAssessment a = resolver.assess(base().changedCount(6).build());
        assertEquals("6", a.facts().get("changedFileCount"));
        assertEquals("COLUMN", a.facts().get("changedCountSource"));
    }
}
