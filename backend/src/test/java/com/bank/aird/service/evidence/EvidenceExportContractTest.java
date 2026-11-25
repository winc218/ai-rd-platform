package com.bank.aird.service.evidence;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.evidence.EvidenceAssessment;
import com.bank.aird.dto.evidence.EvidenceExportRow;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.AncestryState;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.EvidenceLevel;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 审计导出契约（AC-7 / 设计 §6 + V41 追加的两列）。
 *
 * <p><b>为什么这份导出的"格式"要写这么多断言</b>：它会离开系统，成为投产/审计材料。
 * 一旦出现空白单元格，读的人会把它当"这里没问题"；一旦 CSV 与 JSON 分叉，两拨人拿着
 * 两份不同的数字开会。这两件事都不是崩溃，而是**看起来一切正常**。</p>
 *
 * <p>本类<b>直接落库造数据</b>（而不是走一遍上传），就是为了能把 {@code @MockBean} 换上去，
 * 从而证明导出链路一次外部调用都没有——走过上传反而会自己造出调用记录。</p>
 */
@SpringBootTest
@Transactional
class EvidenceExportContractTest {

    private static final String CODE = "c0de1111aaaa2222bbbb3333cccc4444dddd5555";
    private static final String REPORT = "rep07777eeee8888ffff9999aaaa0000bbbb1111";

    @Autowired
    private EvidenceExportService exportService;
    @Autowired
    private EvidenceFactsCollector factsCollector;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private CodeGenVerifyRecordRepository verifyRecordRepository;
    @Autowired
    private TestReportIngestRepository ingestRepository;
    @Autowired
    private IdGenerator idGenerator;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private GitLabApiClient gitLabApiClient;
    @MockBean
    private GitHubApiClient gitHubApiClient;

    // ---------- 夹具 ----------

    private Requirement requirement(String tag) {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-EXP-" + tag + "-" + r.getId());
        r.setTitle("导出用例 " + tag);
        r.setStatus(RequirementStatus.CODE_GEN_REVIEWING);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    /** 造一条「⑤ 已回查通过」的任务链（没有它，⑤⑦ 全是 E0，导出件看不出东西）。 */
    private void seedTaskChain(Requirement req, int changedFileCount) {
        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(req.getId());
        task.setMode(CodeGenMode.LOCAL);
        task.setStatus(CodeGenStatus.VERIFIED);
        task.setRepoId(null);
        task.setBranchName("feature/" + req.getCode());
        task.setCommitSha(CODE);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        codeGenTaskRepository.saveAndFlush(task);

        CodeGenVerifyRecord record = new CodeGenVerifyRecord();
        record.setId(idGenerator.nextId());
        record.setCodeGenTaskId(task.getId());
        record.setBranchName(task.getBranchName());
        record.setBranchExists(true);
        record.setCommitExists(true);
        record.setHeadCommit(CODE);
        record.setDiffSummary("变更文件数：" + changedFileCount);
        record.setChangedFileCount(changedFileCount);
        record.setPassed(true);
        record.setOperator("张开发");
        record.setVerifyTime(Instant.parse("2026-11-20T10:00:00Z"));
        record.setAuthorName("张开发");
        record.setAuthorEmail("export@abc-bank.com");
        record.setIdentityMatched(Boolean.TRUE);
        verifyRecordRepository.saveAndFlush(record);
    }

    /**
     * 造一条⑥ 的报告行。
     *
     * @param treeVerified 代码树对账结论（null = V40 之前的历史行）
     * @param ancestry     祖先关系（null = 没探测）
     */
    private TestReportIngest seedIngest(Requirement req, Boolean treeVerified, AncestryState ancestry) {
        TestReportIngest row = new TestReportIngest();
        row.setId(idGenerator.nextId());
        row.setRequirementId(req.getId());
        row.setStage(MergedStageEnum.UNIT_TEST_VERIFY);
        row.setCommitSha(CODE);
        row.setBuildInfoCommit(CODE);
        row.setOwnership(TestReportIngest.Ownership.VERIFIED);
        row.setOwnershipBasis(TestReportIngest.Basis.PLATFORM);
        row.setReceiptState(TestReportIngest.ReceiptState.PASS);
        row.setCaseCount(12);
        row.setFailureCount(0);
        row.setSource("UPLOAD");
        row.setIngestedBy("张开发");
        row.setIngestedAt(Instant.parse("2026-11-20T11:00:00Z"));
        row.setReportTreeVerified(treeVerified);
        row.setReportTreeNote(treeVerified == null ? null : "VERIFIED：约定路径下 3 份文件与上传件 sha256 一致");
        row.setReportCommit(treeVerified == null ? null : REPORT);
        row.setAncestryState(ancestry);
        row.setAncestryNote(ancestry == null ? null : ancestry.getLabel());
        return ingestRepository.saveAndFlush(row);
    }

    private List<EvidenceExportRow> rowsOf(Requirement req) {
        List<EvidenceAssessment> assessments = factsCollector.flatten(factsCollector.collectAll(req.getId()));
        return exportService.toRows(req, assessments);
    }

    private EvidenceExportRow rowOf(List<EvidenceExportRow> rows, MergedStageEnum stage) {
        for (EvidenceExportRow row : rows) {
            if (row.stageOrder().equals(String.valueOf(stage.getOrder()))) {
                return row;
            }
        }
        throw new AssertionError("导出行里没有阶段 " + stage);
    }

    // ---------- 判据①②：列结构 ----------

    @Test
    @DisplayName("① 21 列、表头唯一真值；CSV 首行含「证据等级」「身份锚」，8 行/需求")
    void headersAndRowCount() {
        Requirement req = requirement("headers");
        seedTaskChain(req, 3);

        List<EvidenceExportRow> rows = rowsOf(req);

        assertEquals(21, EvidenceExportService.HEADERS.size(), "列数变了要同步改设计 §6.2");
        assertTrue(EvidenceExportService.HEADERS.contains("证据等级"));
        assertTrue(EvidenceExportService.HEADERS.contains("身份锚"));
        assertTrue(EvidenceExportService.HEADERS.contains("祖先关系"), "V41 起必须有这一列");
        assertTrue(EvidenceExportService.HEADERS.contains("为什么不是 E4"));
        assertEquals(8, rows.size(), "8 个阶段各一行");
        for (EvidenceExportRow row : rows) {
            assertEquals(21, row.cells().size(), "每行的格子数必须与表头一致");
        }

        String csv = new String(exportService.toCsv(rows), StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("\uFEFF"), "CSV 必须带 BOM（Excel 双击不乱码）");
        String[] lines = csv.substring(1).split("\r\n");
        assertEquals("需求编号,需求标题,阶段序号,阶段名称,阶段状态,证据等级,证据等级说明,身份锚,身份锚说明,"
                        + "为什么不是上一档,判定依据,被验提交(全sha),被验提交(短sha),分支,作者邮箱(自述),"
                        + "报告所在提交(全sha),报告接收时间,数据完整性,判定时间,祖先关系,为什么不是 E4",
                lines[0], "表头逐字固定（唯一真值在 HEADERS）");
        assertEquals(1 + 8, lines.length, "表头 + 8 行");
    }

    @Test
    @DisplayName("② CSV 与 JSON 同源：列数、列名、每行每格逐字相同")
    void csvAndJsonShareOneSource() {
        Requirement req = requirement("samesource");
        seedTaskChain(req, 3);
        seedIngest(req, Boolean.TRUE, AncestryState.UNSUPPORTED);

        List<EvidenceExportRow> rows = rowsOf(req);
        String csv = new String(exportService.toCsv(rows), StandardCharsets.UTF_8).substring(1);
        String json = new String(exportService.toJson(rows), StandardCharsets.UTF_8);

        List<List<String>> csvRows = parseCsv(csv);
        JsonNode jsonRows;
        try {
            jsonRows = new ObjectMapper().readTree(json);
        } catch (Exception e) {
            throw new AssertionError("JSON 解析失败：" + e.getMessage(), e);
        }
        assertEquals(csvRows.size() - 1, jsonRows.size(), "两种格式的行数必须一致");

        for (int i = 0; i < jsonRows.size(); i++) {
            List<String> csvCells = csvRows.get(i + 1);
            JsonNode jsonRow = jsonRows.get(i);
            assertEquals(21, jsonRow.size(), "JSON 每行也必须是 21 个字段");
            int col = 0;
            for (Map.Entry<String, JsonNode> field : iterable(jsonRow.fields())) {
                assertEquals(csvRowCell(csvCells, col), field.getValue().asText(),
                        "第 " + (i + 1) + " 行第 " + (col + 1) + " 列（" + field.getKey() + "）两种格式不一致");
                col++;
            }
        }
    }

    @Test
    @DisplayName("③ 没有空白格、没有裸符号占位（- / — / / / N/A）")
    void noBlankCellsAndNoBareSymbols() {
        Requirement req = requirement("blank");
        seedTaskChain(req, 3);
        seedIngest(req, Boolean.TRUE, AncestryState.NOT_DESCENDANT);

        List<EvidenceExportRow> rows = rowsOf(req);
        for (EvidenceExportRow row : rows) {
            for (String cell : row.cells()) {
                assertNotNull(cell, "占位不许用 null（渲染出来就是空白）");
                assertFalse(cell.trim().isEmpty(), "空格子在审计里等于「这里没问题」");
                assertFalse(List.of("-", "—", "/", "N/A").contains(cell.trim()),
                        "裸符号不携带语义，分不清「不适用」与「没采集」：" + cell);
            }
        }
    }

    @Test
    @DisplayName("④ 占位词封闭：空格子只能取约定词表里的值")
    void placeholderVocabularyIsClosed() {
        Requirement req = requirement("placeholder");
        // 什么证据都没有的需求：①②③④⑤ 全是 E0/E1，⑥⑦⑧ 没有报告
        List<EvidenceExportRow> rows = rowsOf(req);
        java.util.Set<String> closed = new java.util.LinkedHashSet<>(List.of(
                EvidenceExportService.NOT_COLLECTED,
                EvidenceExportService.NOT_APPLICABLE,
                EvidenceExportService.NOT_REGISTERED,
                EvidenceExportService.UPLOAD_ONLY,
                EvidenceExportService.AT_CAP,
                EvidenceExportService.NOT_IMPLEMENTED,
                EvidenceExportService.NO_ORDERING_YET,
                EvidenceExportService.NO_REPORT_CHANNEL,
                EvidenceExportService.NO_REPORT,
                EvidenceExportService.NO_EVIDENCE_CHAIN,
                EvidenceExportService.HIST_NO_TREE,
                EvidenceExportService.HIST_IMPLIED_COUNT,
                EvidenceExportService.HIST_MISSING_COUNT,
                EvidenceExportService.HIST_COMPLETE));

        EvidenceExportRow first = rowOf(rows, MergedStageEnum.REQUIREMENT_REVIEW);
        assertEquals(EvidenceExportService.NOT_REGISTERED, first.codeCommitFull(), "没登记提交 → 未登记");
        assertEquals(EvidenceExportService.NOT_REGISTERED, first.branchName());
        assertEquals(EvidenceExportService.NO_REPORT, first.ingestedAt(), "没收到报告 → 明说，不许留白");
        assertEquals(EvidenceExportService.NO_REPORT_CHANNEL, first.whyNotE4(), "① 没有报告通道");
        assertTrue(closed.contains(first.whyNotE4()));

        // 没做过探测的⑥：祖先关系必须是「未采集」，不是空白也不是「未判定」
        EvidenceExportRow unitTest = rowOf(rows, MergedStageEnum.UNIT_TEST_VERIFY);
        assertEquals(EvidenceExportService.NOT_COLLECTED, unitTest.ancestryState());
        assertEquals(EvidenceExportService.NO_ORDERING_YET, unitTest.whyNotE4());
    }

    // ---------- 判据⑤：历史行 ----------

    @Test
    @DisplayName("⑤ 历史行（没做过树对账）→ 第 18 列固定文案，且等级 E2")
    void historicalRowIsLabelledAndStaysE2() {
        Requirement req = requirement("history");
        seedTaskChain(req, 3);
        seedIngest(req, null, null);

        List<EvidenceExportRow> rows = rowsOf(req);
        EvidenceExportRow unitTest = rowOf(rows, MergedStageEnum.UNIT_TEST_VERIFY);

        assertEquals("E2", unitTest.evidenceLevel(), "历史报告只能到 E2（没做过树对账）");
        // 第 18 列是导出给客户看的整句文案：equals 守"逐字一致"，assertReadable 守"不是乱码"。
        com.bank.aird.support.TextInvariants.assertReadable(unitTest.dataIntegrity(), "第 18 列 dataIntegrity");
        assertEquals("历史数据（接收时未做代码树对账，报告无法升级至 E3）", unitTest.dataIntegrity(),
                "第 18 列的文案是设计 §6.4 逐字规定的");
        assertEquals(EvidenceExportService.NOT_COLLECTED, unitTest.ancestryState());
    }

    // ---------- 判据⑥：祖先关系与「为什么不是 E4」 ----------

    @Test
    @DisplayName("⑥ GitLab：祖先关系写「该平台不支持祖先关系查询」，不写成「未判定」")
    void unsupportedPlatformIsNotUnknown() {
        Requirement req = requirement("gitlab");
        seedTaskChain(req, 3);
        seedIngest(req, Boolean.TRUE, AncestryState.UNSUPPORTED);

        EvidenceExportRow unitTest = rowOf(rowsOf(req), MergedStageEnum.UNIT_TEST_VERIFY);

        assertEquals("E3", unitTest.evidenceLevel());
        assertEquals("该平台不支持祖先关系查询", unitTest.ancestryState(),
                "「未判定」读起来像「这次没查到」，会被当成重试就能解决");
        assertEquals("该托管平台未提供提交祖先关系查询", unitTest.whyNotE4());
    }

    @Test
    @DisplayName("⑥ E4 达成 → 「为什么不是 E4」写「已是本平台可达上限」")
    void e4RowIsAtCap() {
        Requirement req = requirement("e4");
        seedTaskChain(req, 3);
        seedIngest(req, Boolean.TRUE, AncestryState.DESCENDANT);

        EvidenceExportRow unitTest = rowOf(rowsOf(req), MergedStageEnum.UNIT_TEST_VERIFY);

        assertEquals("E4", unitTest.evidenceLevel());
        assertEquals(EvidenceExportService.AT_CAP, unitTest.whyNotE4());
        assertEquals("报告提交在被验提交之后", unitTest.ancestryState());
    }

    // ---------- 判据⑦：零外部调用、零写入 ----------

    @Test
    @DisplayName("⑦ 导出零外部调用、零写入（两个 Git 客户端一次未碰、接收流水与审计行数不变）")
    void exportTouchesNothing() {
        Requirement req = requirement("nocall");
        seedTaskChain(req, 3);
        seedIngest(req, Boolean.TRUE, AncestryState.DESCENDANT);

        Integer ingestsBefore = jdbcTemplate.queryForObject(
                "select count(*) from test_report_ingest", Integer.class);
        Integer auditsBefore = jdbcTemplate.queryForObject("select count(*) from audit_log", Integer.class);

        List<EvidenceExportRow> rows = rowsOf(req);
        exportService.toCsv(rows);
        exportService.toJson(rows);

        verifyNoInteractions(gitLabApiClient);
        verifyNoInteractions(gitHubApiClient);
        assertEquals(ingestsBefore, jdbcTemplate.queryForObject(
                "select count(*) from test_report_ingest", Integer.class), "导出不改接收流水");
        assertEquals(auditsBefore, jdbcTemplate.queryForObject(
                "select count(*) from audit_log", Integer.class), "导出服务本身不写审计（审计由控制器写）");
    }

    // ---------- 工具 ----------

    /** 极简 CSV 解析（本类的数据里没有换行，够用；有引号转义）。 */
    private List<List<String>> parseCsv(String csv) {
        List<List<String>> out = new ArrayList<>();
        for (String line : csv.split("\r\n")) {
            if (line.isEmpty()) {
                continue;
            }
            List<String> cells = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            boolean quoted = false;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (quoted) {
                    if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cur.append('"');
                        i++;
                    } else if (c == '"') {
                        quoted = false;
                    } else {
                        cur.append(c);
                    }
                } else if (c == '"') {
                    quoted = true;
                } else if (c == ',') {
                    cells.add(cur.toString());
                    cur.setLength(0);
                } else {
                    cur.append(c);
                }
            }
            cells.add(cur.toString());
            out.add(cells);
        }
        return out;
    }

    private String csvRowCell(List<String> cells, int index) {
        return index < cells.size() ? cells.get(index) : "";
    }

    private <T> Iterable<T> iterable(java.util.Iterator<T> it) {
        List<T> list = new ArrayList<>();
        it.forEachRemaining(list::add);
        return list;
    }

    @Test
    @DisplayName("元断言：8 行都带非空等级与身份锚说明（界面/导出件都直接渲染）")
    void everyRowHasBothDimensions() {
        Requirement req = requirement("dims");
        List<EvidenceExportRow> rows = rowsOf(req);
        for (EvidenceExportRow row : rows) {
            assertNotNull(row.evidenceLevel());
            assertFalse(row.levelStatement().isBlank());
            assertNotNull(row.identityAnchor());
            assertFalse(row.anchorStatement().isBlank());
            assertFalse(row.nextLevelBlocker().isBlank());
            assertEquals(EvidenceLevel.valueOf(row.evidenceLevel()).name(), row.evidenceLevel());
        }
    }
}
