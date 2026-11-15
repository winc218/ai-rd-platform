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
 * 默认配置（未显式配 {@code app.report.self-declared-policy}）：自证报告仍按 {@code ACCEPT} 处理。
 *
 * <p>这条守的是「默认值不能悄悄变」：{@code BLOCK} 会让「客户 CICD、平台无提交记录」的场景在 ⑥⑦
 * 全卡死，所以默认必须是保持现网行为的 {@code ACCEPT}——要收紧是部署方的显式选择，
 * 不该由我们替客户默认做（见 {@code application.yml} 的注释）。</p>
 *
 * <p>与 {@link ReportSelfDeclaredPolicyBlockTest} 成对：同一个 service、同一份输入，只有配置不同。
 * 两条都不许 mock——要验的正是「配置有没有真的接上」。</p>
 */
@SpringBootTest
class ReportSelfDeclaredPolicyAcceptByDefaultTest {

    private static final String SELF_DECLARED_COMMIT = "c1c1c1c1c1c1c1c1c1c1c1c1c1c1c1c1c1c1c1c1";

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

    /** 默认生效值必须是 ACCEPT，且透视里能看到——否则「默认放行」这件事本身无从核实。 */
    @Test
    @DisplayName("运行时配置透视显示默认生效值为 ACCEPT")
    void effectivePolicyDefaultsToAccept() {
        SystemRuntimeConfigVO.ReportPolicyVO policy = systemConfigService.current().report();

        assertNotNull(policy);
        assertEquals("ACCEPT", policy.selfDeclaredPolicy());
        assertFalse(policy.selfDeclaredBlocked());
    }

    @Test
    @DisplayName("未配置策略时：自证报告仍判 VERIFIED + SELF_DECLARED（保持现网行为）")
    void selfDeclaredIsVerifiedByDefault() {
        TestReportIngest row = ingestSelfDeclared();

        assertEquals(TestReportIngest.Ownership.VERIFIED, row.getOwnership(),
                "默认 ACCEPT：无 codegen 记录的客户 CICD 场景必须能进门禁，否者 ⑥⑦ 全卡死");
        assertEquals(TestReportIngest.Basis.SELF_DECLARED, row.getOwnershipBasis(),
                "成立也要标来源：⑧ 报告据此打出「读数来源：外部报告（自证）」");
        assertTrue(row.getNote().contains("自证通过"), row.getNote());
        assertFalse(row.getNote().contains("BLOCK"), "默认路径不该出现 BLOCK 字样：" + row.getNote());
    }
}
