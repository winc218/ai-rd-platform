package com.bank.aird.service.codegen;

import com.bank.aird.ai.AiGateway;
import com.bank.aird.ai.AiMode;
import com.bank.aird.ai.AiResult;
import com.bank.aird.ai.AiRunMeta;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.codegen.FileRetryRequest;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

/**
 * <b>负向边界</b>：一次"按文件重做"不许碰到本笔范围以外的东西。
 *
 * <p>这个类只有一种断言形态——<b>重做前后逐列相等</b>。它看起来"什么都没测"，
 * 实际是这两条 AC 唯一可能的形状：</p>
 * <ul>
 *   <li><b>J10 / AC10</b>：{@code artifact_result} 一行一列都不许变。那是自动闭环（④→⑧）的
 *       <b>门禁依据</b>；有人为了"顺手同步一下判定结果"把重做结果写进去，就会改写门禁的输入。
 *       没有这一条，"不动自闭环"只是文档里的一句话。</li>
 *   <li><b>J22 / AC11</b>：故事集合、AC 行数与主键、验收三列、{@code acceptance_basis} 行数、
 *       {@code test_report} 最大版本，逐项相等。顺手"重出一次报告"或"刷新一下验收态"，
 *       会让用户刚验完的 AC 全变成未验收——而<b>这条只有它会抓</b>，别处没有任何断言。</li>
 * </ul>
 *
 * <h3>为什么快照走裸 SQL 而不走实体</h3>
 * <p>判据要求"<b>逐列</b>相等"，包含本笔并不关心的列（{@code metrics_json} / {@code detail_text}）。
 * 走实体会被将来的字段映射变化悄悄绕过（加了列但没进快照 = 断言看不见它变）。
 * 裸 SQL 的列清单写死在这里，多一列就必须回来改这段——那正是我们要的摩擦。</p>
 */
@SpringBootTest
class FileLevelRetryBoundaryTest {

    private static final String PATH_A = "src/main/java/com/bank/gen/AlphaService.java";
    private static final String PATH_B = "src/main/java/com/bank/gen/BetaService.java";
    private static final String PATH_C = "src/main/java/com/bank/gen/GammaService.java";
    private static final String CONTENT_B = "package com.bank.gen;\n\npublic class BetaService {\n    void b() {}\n}\n";

    @Autowired
    private FileLevelRetryService service;
    @Autowired
    private GeneratedFileStore store;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private IdGenerator idGenerator;

    @MockBean
    private AiGateway aiGateway;

    private FileRetryFixtures fixtures;
    private FileRetryFixtures.Seeded seeded;

    @BeforeEach
    void setUp() {
        fixtures = new FileRetryFixtures(idGenerator, requirementRepository, userStoryRepository,
                codeGenTaskRepository, store);
        seeded = fixtures.task("boundary", CodeGenStatus.GENERATED, List.of(
                FileRetryFixtures.artifact(PATH_A, "package com.bank.gen;\n\npublic class AlphaService {\n}\n", "CREATE"),
                FileRetryFixtures.artifact(PATH_B, CONTENT_B, "MODIFY"),
                FileRetryFixtures.artifact(PATH_C, "package com.bank.gen;\n\npublic class GammaService {\n}\n", "CREATE")));
        seedClosureTables();
    }

    @AfterEach
    void removeSeededRows() {
        Long reqId = seeded.requirementId();
        jdbcTemplate.update("delete from acceptance_basis where ac_id in ("
                + "select ac.id from acceptance_criteria ac join user_story s on ac.user_story_id = s.id "
                + "where s.requirement_id = ?)", reqId);
        jdbcTemplate.update("delete from acceptance_criteria where user_story_id in "
                + "(select id from user_story where requirement_id = ?)", reqId);
        jdbcTemplate.update("delete from artifact_result where requirement_id = ?", reqId);
        jdbcTemplate.update("delete from test_report where requirement_id = ?", reqId);
    }

    // ---------- J10 / AC10 ----------

    @Test
    @DisplayName("J10 重做后 artifact_result 行数与 (user_story_id, stage, file_name, passed, retry_round, metrics_json, detail_text) 逐列相等")
    void j10ArtifactResultIsUntouched() {
        List<String> before = artifactResultSnapshot();
        assertEquals(2, before.size(), "夹具必须真的有两行 —— 空表快照对任何变异都绿，等于没测");

        runSuccessfulRetry();

        assertEquals(before, artifactResultSnapshot(),
                "按文件重做不许改写 artifact_result：那是自动闭环 ④→⑧ 的门禁依据，"
                        + "顺手'同步一下判定结果'改的就是门禁的输入");
    }

    // ---------- J22 / AC11 ----------

    @Test
    @DisplayName("J22 重做后 故事集合/AC 主键与验收三列/acceptance_basis 行数/test_report 最大版本 逐项相等")
    void j22VersionAcceptanceAndReportsAreUntouched() {
        Map<String, Object> before = domainSnapshot();
        assertEquals(1, ((List<?>) before.get("stories")).size(), "夹具要有一条故事");
        assertEquals(1, ((List<?>) before.get("acceptanceCriteria")).size(), "夹具要有一条 AC");
        assertEquals(1, ((Number) before.get("acceptanceBasisCount")).intValue(), "夹具要有一条验收依据");
        assertEquals(2, ((Number) before.get("testReportMaxVersion")).intValue(),
                "夹具要有两版测试报告（v1 / v2）");

        runSuccessfulRetry();

        assertEquals(before, domainSnapshot(),
                "重做只改 code_gen_file 的那几行。故事集合、AC 验收态、验收依据、报告版本任何一项变动，"
                        + "都会让用户'刚验完的 AC 全变成未验收'或'⑤ 的一个文件改动牵动 ⑧ 的确认态'");
    }

    // ==================== 脚手架 ====================

    private void runSuccessfulRetry() {
        Map<String, Object> file = new LinkedHashMap<>();
        file.put("fileName", PATH_B);
        file.put("content", CONTENT_B + "\n// 重写\n");
        file.put("changeType", "MODIFY");
        AiRunMeta meta = new AiRunMeta(9_900_004L, AiMode.REAL, "test-model", "code_generate", "3.2.0",
                120L, 1000, 2000, "stop", Instant.now(), null);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(AiResult.of(List.of(file), meta));

        service.retryFiles(seeded.taskId(), 7L, "张开发",
                new FileRetryRequest(List.of(PATH_B), null, "边界用例：跑一次成功的重做"));
    }

    /** {@code artifact_result} 全部行（本笔要求"全部行 + 逐列"，所以不筛 stage 也不筛 passed）。 */
    private List<String> artifactResultSnapshot() {
        return jdbcTemplate.query("select user_story_id, stage, file_name, passed, retry_round, "
                        + "metrics_json, detail_text from artifact_result where requirement_id = ? order by id",
                (rs, i) -> rs.getLong("user_story_id") + "|" + rs.getString("stage") + "|"
                        + rs.getString("file_name") + "|" + rs.getBoolean("passed") + "|"
                        + rs.getInt("retry_round") + "|" + rs.getString("metrics_json") + "|"
                        + rs.getString("detail_text"),
                seeded.requirementId());
    }

    private Map<String, Object> domainSnapshot() {
        Long reqId = seeded.requirementId();
        List<Long> stories = jdbcTemplate.queryForList(
                "select id from user_story where requirement_id = ? order by id", Long.class, reqId);
        List<String> acs = jdbcTemplate.query(
                "select ac.id, ac.accepted_by, ac.accept_round, ac.gate_at_accept from acceptance_criteria ac "
                        + "join user_story s on ac.user_story_id = s.id where s.requirement_id = ? order by ac.id",
                (rs, i) -> rs.getLong("id") + "|" + rs.getObject("accepted_by") + "|"
                        + rs.getObject("accept_round") + "|" + rs.getString("gate_at_accept"),
                reqId);
        int basisCount = jdbcTemplate.queryForObject(
                "select count(*) from acceptance_basis b join acceptance_criteria ac on b.ac_id = ac.id "
                        + "join user_story s on ac.user_story_id = s.id where s.requirement_id = ?",
                Integer.class, reqId);
        int maxVersion = jdbcTemplate.queryForObject(
                "select coalesce(max(version), -1) from test_report where requirement_id = ?",
                Integer.class, reqId);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("stories", stories);
        out.put("acceptanceCriteria", acs);
        out.put("acceptanceBasisCount", basisCount);
        out.put("testReportMaxVersion", maxVersion);
        return out;
    }

    /** 造"本笔不该碰"的周边事实：{@code artifact_result} 两行、AC 验收态、验收依据、两版报告。 */
    private void seedClosureTables() {
        Long reqId = seeded.requirementId();
        Requirement requirement = requirementRepository.findById(reqId).orElseThrow();
        Long storyId = userStoryRepository.findByRequirementId(reqId).get(0).getId();
        Long acId = idGenerator.nextId();

        jdbcTemplate.update("insert into artifact_result (id, requirement_id, stage, user_story_id, file_name,"
                        + " metrics_json, detail_text, passed, retry_round) values (?,?,?,?,?,?,?,?,?)",
                idGenerator.nextId(), reqId, "CODE_GEN_REVIEW", storyId, PATH_B,
                "{\"blocker\":0}", "评审通过", true, 0);
        jdbcTemplate.update("insert into artifact_result (id, requirement_id, stage, user_story_id, file_name,"
                        + " metrics_json, detail_text, passed, retry_round) values (?,?,?,?,?,?,?,?,?)",
                idGenerator.nextId(), reqId, "UNIT_TEST_VERIFY", storyId, PATH_A,
                "{\"coverage\":0.91}", "单测通过", true, 1);

        jdbcTemplate.update("insert into acceptance_criteria (id, user_story_id, code, content, status,"
                        + " accepted_by, accepted_at) values (?,?,?,?,?,?,?)",
                acId, storyId, "AC-" + requirement.getCode() + "-1", "正常路径：提交后系统正确处理", "CLARIFIED",
                7L, Instant.now());
        jdbcTemplate.update("update acceptance_criteria set accept_round = ?, gate_at_accept = ? where id = ?",
                2, "GATE_ON", acId);

        jdbcTemplate.update("insert into acceptance_basis (id, ac_id, accept_round, seq, kind, statement,"
                        + " recorded_by, recorded_at) values (?,?,?,?,?,?,?,?)",
                idGenerator.nextId(), acId, 2, 1, "MANUAL", "以 2026-11-28 验收会议纪要为准", 7L, Instant.now());

        jdbcTemplate.update("insert into test_report (id, requirement_id, content_markdown, version)"
                + " values (?,?,?,?)", idGenerator.nextId(), reqId, "# 报告 v1", 1);
        jdbcTemplate.update("insert into test_report (id, requirement_id, content_markdown, version)"
                + " values (?,?,?,?)", idGenerator.nextId(), reqId, "# 报告 v2", 2);
    }
}
