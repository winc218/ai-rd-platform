package com.bank.aird.ai;

import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SpecDocument;
import com.bank.aird.service.MockAiService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Mock（演示）模式的预评审留痕也必须带 {@code specVersion}。
 *
 * <p><b>这是真机冒烟抓到的</b>：`specVersion` 原先只有 {@code RealAiGateway} 写，
 * Mock 链路不写。而默认部署就是 Mock —— 于是"刷新后还能看到上次意见"这个修复
 * 在演示态下<strong>完全不生效</strong>，读侧找不到版本匹配的留痕，返回 null，
 * 页面照旧空态。</p>
 *
 * <p>单测与契约测试都覆盖不到这一层：它们喂的是"已经带 specVersion 的留痕"。
 * 只有把应用真正起起来、点一次预评审、再 GET 一次，才会看见这个缺口——
 * 这正是项目铁律 4「界面缺陷必须在真实入口验证」的由来。</p>
 *
 * <p>修复口径与真实链路对齐：<b>两条链路写同样的元数据</b>。不给 Mock 单独开一套
 * 例外，否则"演示时看不到、上线才看得到"会变成一条只有客户才会踩到的坑。</p>
 */
class MockSpecReviewRecordsSpecVersionTest {

    @Test
    void mockSpecReviewRecordsSpecVersionForReadBack() {
        MockAiService mockAiService = mock(MockAiService.class);
        AiRunRecorder recorder = mock(AiRunRecorder.class);
        when(recorder.recordSuccess(any(), any(), any(), anyString(), anyString(), anyMap()))
                .thenReturn(9900001L);
        MockAiGateway gateway = new MockAiGateway(mockAiService, recorder);

        Requirement req = new Requirement();
        req.setId(1L);
        SpecDocument doc = new SpecDocument();
        doc.setId(9L);
        doc.setRequirementId(1L);
        doc.setVersion(4);

        gateway.specReview(AiCallContext.of(
                com.bank.aird.enums.SkillStageEnum.SPEC_REVIEW,
                com.bank.aird.enums.MergedStageEnum.SPEC_REVIEW, 1L), req, doc);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(recorder).recordSuccess(any(), any(), any(), anyString(), anyString(), captor.capture());

        Map<String, Object> written = captor.getValue();
        assertEquals(4, written.get("specVersion"),
                "留痕必须写清这条意见针对哪一版需规，否则读侧无从匹配");
        // 原有字段不许丢：needsHumanConfirm 显式写 false 是门禁 fail-closed 的前提
        assertEquals(Boolean.FALSE, written.get("needsHumanConfirm"));
        assertEquals(Boolean.FALSE, written.get("skillApplied"));
        assertTrue(written.containsKey("specVersion"));
    }

    @Test
    void mockSpecReviewWithoutSpecOmitsVersionInsteadOfFakingZero() {
        MockAiService mockAiService = mock(MockAiService.class);
        AiRunRecorder recorder = mock(AiRunRecorder.class);
        when(recorder.recordSuccess(any(), any(), any(), anyString(), anyString(), anyMap()))
                .thenReturn(9900002L);
        MockAiGateway gateway = new MockAiGateway(mockAiService, recorder);

        Requirement req = new Requirement();
        req.setId(1L);

        gateway.specReview(AiCallContext.of(
                com.bank.aird.enums.SkillStageEnum.SPEC_REVIEW,
                com.bank.aird.enums.MergedStageEnum.SPEC_REVIEW, 1L), req, null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(recorder).recordSuccess(any(), any(), any(), anyString(), anyString(), captor.capture());

        assertTrue(!captor.getValue().containsKey("specVersion"),
                "拿不到版本就不要写这个键——写 0 会让读侧把它当成 v0 去匹配");
    }
}
