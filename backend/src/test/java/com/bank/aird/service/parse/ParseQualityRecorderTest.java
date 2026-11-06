package com.bank.aird.service.parse;

import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.SkillExecutionLogRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 解析质量记录（T11，对齐 07 §26.5）：写入 {@code SkillExecutionLog} 扩展字段 + 阶段质量统计。
 */
@SpringBootTest
@Transactional
class ParseQualityRecorderTest {

    @Autowired
    private ParseQualityRecorder recorder;
    @Autowired
    private SkillExecutionLogRepository logRepository;
    @Autowired
    private RequirementRepository requirementRepository;

    private Long anyRequirementId() {
        return requirementRepository.findAll().stream().map(Requirement::getId).findFirst()
                .orElseThrow(() -> new IllegalStateException("无需求种子数据"));
    }

    @Test
    void recordsLevelRetriedDegradedAndCost() {
        Long reqId = anyRequirementId();
        recorder.record(reqId, AiStructuredOutputService.STAGE_REQ_REVIEW, "mock-model",
                new AiJsonParser.ParsedJson("{\"score\":88}", ResilientJsonParser.LEVEL_FIELD_REGEX, true, true),
                true, 17L);

        List<SkillExecutionLog> rows = logRepository.findByRequirementIdOrderByIdAsc(reqId).stream()
                .filter(r -> AiStructuredOutputService.STAGE_REQ_REVIEW.equals(r.getStage()))
                .toList();
        assertFalse(rows.isEmpty(), "应写入解析质量记录");
        SkillExecutionLog row = rows.get(rows.size() - 1);
        assertEquals(4, row.getParseLevel());
        assertTrue(row.getRetried());
        assertTrue(row.getDegraded());
        assertEquals(17L, row.getParseCostMs());
        assertEquals(ParseQualityRecorder.STATUS_HUMAN_CONFIRM, row.getExecStatus(), "L4 → 需人工确认状态");
        assertTrue(row.getExecResultJson().contains("parseLevel"));
    }

    @Test
    void statsDistributionAndRatios() {
        Long reqId = anyRequirementId();
        String stage = "T11_STATS_TEST";
        recorder.record(reqId, stage, "m", new AiJsonParser.ParsedJson("{}", 1, false, false), false, 1L);
        recorder.record(reqId, stage, "m", new AiJsonParser.ParsedJson("{}", 2, false, false), false, 1L);
        recorder.record(reqId, stage, "m", new AiJsonParser.ParsedJson("{}", 4, true, true), false, 1L);

        ParseQualityRecorder.QualityStats stats = recorder.stats(stage);
        assertEquals(3, stats.total());
        assertTrue(stats.levelDistribution().containsKey(1));
        assertTrue(stats.levelDistribution().containsKey(4));
        // L1+L2 占比 = 2/3
        assertTrue(Math.abs(stats.l1l2Ratio() - (2.0 / 3.0)) < 1e-6);
        assertTrue(stats.degradedRatio() > 0, "存在 L3+ 降级");
    }
}
