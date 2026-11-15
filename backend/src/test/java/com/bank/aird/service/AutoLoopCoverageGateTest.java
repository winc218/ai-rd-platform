package com.bank.aird.service;

import com.bank.aird.ai.AiCallContext;
import com.bank.aird.ai.AiGateway;
import com.bank.aird.ai.AiResult;
import com.bank.aird.service.parse.AiStructuredOutputService;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageBlockRecord;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.StageBlockRecordRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 自闭环编排的放行判定（AC-37）：<b>文件都过了，但覆盖率没采到，阶段也不能判通过</b>。
 *
 * <p>这是 AC-37 里最要紧的一条断言。改之前 {@code AutoLoopOrchestrator:123} 只读
 * {@code fr.get("passed")}：模型只要能说「文件达标」，阶段就 PASS，报告里写什么它根本不知道。
 * 于是「报告说覆盖率未采集」与「阶段已放行」可以同时成立。</p>
 *
 * <p>现在判定收口到 {@link StageGate}：文件级 + 覆盖率合成一个 {@link GateResult}。
 * 本类用桩把「覆盖率未采集」造出来（真实链路正是这样：REAL 模式的
 * {@code SkillOutputAdapter} 只吐 fileName/passed，不带 metrics），断言阶段被阻断，
 * 且阻断原因能让读到的人分清「该改代码」还是「该接执行器」。</p>
 */
class AutoLoopCoverageGateTest {

    private static final long REQ_ID = 9001L;
    private static final long STORY_ID = 7001L;

    private final MockAiService mockAiService = mock(MockAiService.class);
    private final ArtifactResultService artifactResultService = mock(ArtifactResultService.class);
    private final UserStoryRepository userStoryRepository = mock(UserStoryRepository.class);
    private final StageBlockRecordRepository blockRecordRepository = mock(StageBlockRecordRepository.class);
    private final AiStructuredOutputService structuredOutputService = mock(AiStructuredOutputService.class);
    private final AiGateway aiGateway = mock(AiGateway.class);
    private final CoverageAggregator aggregator = mock(CoverageAggregator.class);
    private final StageGate stageGate = new StageGate(aggregator);

    private AutoLoopOrchestrator orchestrator() {
        return new AutoLoopOrchestrator(mockAiService, artifactResultService, userStoryRepository,
                blockRecordRepository, structuredOutputService, aiGateway, stageGate, new com.bank.aird.common.IdGenerator());
    }

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(REQ_ID);
        r.setCode("REQ-T1");
        r.setTitle("转账限额");
        return r;
    }

    private void givenOneStoryWithPassedFiles() {
        UserStory story = new UserStory();
        story.setId(STORY_ID);
        story.setCode("STORY-1");
        story.setRequirementId(REQ_ID);
        when(userStoryRepository.findByRequirementId(REQ_ID)).thenReturn(List.of(story));

        Map<String, Object> file = new LinkedHashMap<>();
        file.put("fileName", "TransferService.java");
        file.put("passed", true);
        // 刻意不带 metrics：真实链路（SkillOutputAdapter）就是这个形状
        when(aiGateway.fileResults(any(AiCallContext.class), any(Requirement.class), any(UserStory.class),
                eq(MergedStageEnum.UNIT_TEST_VERIFY), anyInt(), anyBoolean()))
                .thenReturn(AiResult.of(List.of(file), null));
    }

    @Test
    void 文件全过但覆盖率未采集时阶段不得通过() {
        givenOneStoryWithPassedFiles();
        when(aggregator.aggregate(REQ_ID))
                .thenReturn(new CoverageSummary(CoverageSample.notCollected(), CoverageSample.notCollected(),
                        CoverageSample.notCollected(), 0));

        AutoLoopOrchestrator.LoopResult result =
                orchestrator().run(requirement(), MergedStageEnum.UNIT_TEST_VERIFY, null);

        assertEquals(AutoLoopOrchestrator.Outcome.BLOCK, result.outcome(),
                "覆盖率没采到就放行，等于用一个没验证过的东西宣布「已验证」：" + result);
        assertNotNull(result.reason());
        assertTrue(result.reason().contains("覆盖率未采集"),
                "阻断原因要能读出来是「没采到」而不是「不合格」：" + result.reason());
    }

    @Test
    void 文件全过且覆盖率达标时正常放行() {
        givenOneStoryWithPassedFiles();
        when(aggregator.aggregate(REQ_ID))
                .thenReturn(new CoverageSummary(CoverageSample.of(96.0), CoverageSample.of(100.0),
                        CoverageSample.of(100.0), 0));

        AutoLoopOrchestrator.LoopResult result =
                orchestrator().run(requirement(), MergedStageEnum.UNIT_TEST_VERIFY, null);

        assertEquals(AutoLoopOrchestrator.Outcome.PASS, result.outcome(),
                "数据齐、文件过，就该放行：" + result);
    }

    @Test
    void 阻断时落阻断记录且原因可追溯() {
        givenOneStoryWithPassedFiles();
        when(aggregator.aggregate(REQ_ID))
                .thenReturn(new CoverageSummary(CoverageSample.notCollected(), CoverageSample.notCollected(),
                        CoverageSample.notCollected(), 0));

        orchestrator().run(requirement(), MergedStageEnum.UNIT_TEST_VERIFY, null);

        ArgumentCaptor<StageBlockRecord> captor = ArgumentCaptor.forClass(StageBlockRecord.class);
        verify(blockRecordRepository).save(captor.capture());
        StageBlockRecord record = captor.getValue();
        assertEquals(MergedStageEnum.UNIT_TEST_VERIFY, record.getStage());
        assertTrue(String.valueOf(record.getReason()).contains("覆盖率未采集"),
                "阻断记录里的原因也要说清是缺数据：" + record.getReason());
    }
}
