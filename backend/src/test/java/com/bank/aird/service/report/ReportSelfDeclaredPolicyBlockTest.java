package com.bank.aird.service.report;

import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.MergedStageEnum;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import com.bank.aird.dto.system.SystemRuntimeConfigVO;
import com.bank.aird.service.SystemConfigService;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code app.report.self-declared-policy=BLOCK}：自证报告判为未验证、不参与放行。
 *
 * <h3>为什么要有这个开关</h3>
 * <p>「自证」= 平台没有该需求的提交记录（客户 CICD / 未跑 codegen），被验 commit 只能取自上传人
 * 声明，{@code build-info.json} 也出自同一个人，比对两边同源、结果恒真。它的数字是真的，
 * 但<b>没有外部锚点</b>。要不要采信这类证据，取决于客户愿不愿意接受这种强度——不该由平台默认替他决定。</p>
 *
 * <h3>为什么默认是 ACCEPT</h3>
 * <p>{@code BLOCK} 会让上述场景在 ⑥⑦ 全卡死（连证据都进不了门禁）。默认保持现网行为（ACCEPT），
 * 收紧由部署方显式配置——见 {@code application.yml} 里那段注释。</p>
 *
 * <h3>为什么这条用例要走真 service、不用 mock</h3>
 * <p>要验的正是「配置真的注入到 service、判定真的按它走」。mock 掉 service 或手工 new 一个实例，
 * 等于自己把配置塞进去再自己断言，测不出 {@code @Value} 有没有接上。</p>
 */
@SpringBootTest(properties = "app.report.self-declared-policy=BLOCK")
class ReportSelfDeclaredPolicyBlockTest {

    /** 与 build-info 里声明的 commit 一致：自证路径下比对恒真，唯一变量就是这个开关。 */
    private static final String SELF_DECLARED_COMMIT = "b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0";

    private static final String JACOCO = """
            <?xml version="1.0" encoding="UTF-8"?>
            <report name="demo">
              <counter type="BRANCH" missed="0" covered="10"/>
              <counter type="LINE" missed="5" covered="45"/>
            </report>
            """;

    @Autowired
    private TestReportIngestService service;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SystemConfigService systemConfigService;

    /**
     * 挑一条<b>没有任何带 commit 的 codegen 任务</b>的需求：这样「平台无该需求的提交记录」成立，
     * 才会走到自证分支。
     */
    private Long requirementWithoutPlatformCommit() {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM requirement r WHERE NOT EXISTS (SELECT 1 FROM code_gen_task t"
                        + " WHERE t.requirement_id = r.id AND t.commit_sha IS NOT NULL)"
                        + " ORDER BY id LIMIT 1",
                Long.class);
        assertFalse(ids.isEmpty(), "种子数据里需要至少一条无平台提交记录的需求");
        return ids.get(0);
    }

    private TestReportIngest ingestSelfDeclared() {
        return service.ingest(requirementWithoutPlatformCommit(),
                new TestReportIngestService.Command(MergedStageEnum.UNIT_TEST_VERIFY, SELF_DECLARED_COMMIT, 1L, "上传人"),
                List.of(
                        new TestReportIngestService.UploadedFile("jacoco.xml",
                                JACOCO.getBytes(StandardCharsets.UTF_8)),
                        new TestReportIngestService.UploadedFile("build-info.json",
                                ("{\"commitSha\":\"" + SELF_DECLARED_COMMIT + "\"}")
                                        .getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    @DisplayName("policy=BLOCK：自证报告判为未验证，且照常落库留痕")
    void selfDeclaredIsNotVerifiedUnderBlockPolicy() {
        TestReportIngest row = ingestSelfDeclared();

        assertEquals(TestReportIngest.Ownership.UNVERIFIABLE, row.getOwnership(),
                "BLOCK 下自证报告不能算「成立」——成立就意味着门禁会拿它放行");
        assertEquals(TestReportIngest.ReceiptState.NOT_VERIFIED, row.getReceiptState(),
                "接收结论必须跟着归属走，不能一边说不成立一边记 PASS");
        assertEquals(TestReportIngest.Basis.SELF_DECLARED, row.getOwnershipBasis(),
                "来源是事实（它确实是自证），采不采信是策略——两者必须分开记，否则事后查不出「为什么被拒」");
        assertTrue(row.getNote().contains("BLOCK"), "note 要写明是配置导致的判定，不然运维会去查代码：" + row.getNote());
        assertTrue(row.getNote().contains("未验证"), row.getNote());
        assertTrue(row.getId() != null, "不成立也要落库留痕：查「传过一份只能自证的报告」靠这一行");
    }

    /**
     * 生效值必须能在运行时配置透视里查到。
     *
     * <p>这是「可发现」那一半：配错（尤其环境变量名拼错）时值会静默回落 ACCEPT，
     * 若透视里看不到生效值，运维没有任何地方能确认自己到底收紧了没有。</p>
     */
    @Test
    @DisplayName("运行时配置透视暴露自证策略的生效值")
    void effectivePolicyIsVisibleInRuntimeConfig() {
        SystemRuntimeConfigVO.ReportPolicyVO policy = systemConfigService.current().report();

        assertNotNull(policy, "运行配置透视里缺少 report 段，等于配置无处可查");
        assertEquals("BLOCK", policy.selfDeclaredPolicy());
        assertTrue(policy.selfDeclaredBlocked());
    }

    /**
     * 「页面显示的生效值」与「实际判定」必须一致。
     *
     * <p>同一个 key 有两条读路径：{@code @Value} 注入 service（判定用）、
     * {@code Environment.getProperty} 供运行配置透视（人看）。默认值/解析若各写一套，
     * 就会出现「页面显示 ACCEPT、实际按 BLOCK 跑」——最难查的那类错。这条把它钉住。</p>
     */
    @Test
    @DisplayName("运行配置的生效值与实际判定一致")
    void configuredPolicyMatchesActualVerdict() {
        SystemRuntimeConfigVO.ReportPolicyVO policy = systemConfigService.current().report();
        TestReportIngest row = ingestSelfDeclared();

        boolean actuallyBlocked = row.getOwnership() == TestReportIngest.Ownership.UNVERIFIABLE;
        assertEquals(policy.selfDeclaredBlocked(), actuallyBlocked,
                "透视里说 " + (policy.selfDeclaredBlocked() ? "BLOCK" : "ACCEPT")
                        + "，实际判定却是 " + (actuallyBlocked ? "BLOCK" : "ACCEPT"));
    }

    /** 数字仍然解析落库：报告本身是真的，只是不能用于放行（与「解析失败」区分开）。 */
    @Test
    @DisplayName("policy=BLOCK：数字仍解析落库，只是不参与放行")
    void numbersStillParsedUnderBlockPolicy() {
        TestReportIngest row = ingestSelfDeclared();

        assertEquals(90.0, row.getLineCoverage(), 0.001, "45/(45+5)=90%");
        assertEquals(100.0, row.getBranchCoverage(), 0.001);
    }
}
