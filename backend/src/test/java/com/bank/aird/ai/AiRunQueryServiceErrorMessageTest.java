package com.bank.aird.ai;

import com.bank.aird.dto.ai.AiExecutionVO;
import com.bank.aird.dto.repo.PageVO;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.repository.SkillRepository;
import com.bank.aird.repository.SkillVersionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 失败原因要能被前端读到（{@code AiExecutionVO.errorMessage}）。
 *
 * <p><b>为什么需要</b>：失败留痕里其实一直存着人话原因（{@code exec_result_json.message}，
 * 写库前已过 {@link AiErrorSanitizer}），但 {@code AiExecutionVO} 只暴露了 {@code errorCode}
 * 这个枚举名。前端拿到的是一条 SQL 不认识的英文码，运维要判断「是 key 错了、还是上游 5xx、
 * 还是模型输出被截断」只能去翻日志。本类锁定「失败行的原因必须出现在 VO 里」这条契约。</p>
 *
 * <p>同时锁定反向契约：<b>成功行不能凭空出现原因</b>（否则前端会给正常记录挂一条红色提示）。</p>
 */
class AiRunQueryServiceErrorMessageTest {

    private final SkillExecutionLogRepository logRepository = mock(SkillExecutionLogRepository.class);
    private final SkillRepository skillRepository = mock(SkillRepository.class);
    private final SkillVersionRepository skillVersionRepository = mock(SkillVersionRepository.class);

    private final AiRunQueryService service = new AiRunQueryService(
            logRepository, skillRepository, skillVersionRepository);

    private static SkillExecutionLog row(String execStatus, String errorCode, String resultJson) {
        SkillExecutionLog r = new SkillExecutionLog();
        r.setId(1L);
        r.setRequirementId(1001L);
        r.setStage("REQUIREMENT_REVIEW");
        r.setAiMode("REAL");
        r.setExecStatus(execStatus);
        r.setErrorCode(errorCode);
        r.setModelName("deepseek-flash");
        r.setLatencyMs(1200);
        r.setStartedAt(Instant.parse("2026-11-13T16:00:00Z"));
        r.setFinishedAt(Instant.parse("2026-11-13T16:00:01.200Z"));
        r.setExecResultJson(resultJson);
        r.setRound(0);
        return r;
    }

    @SuppressWarnings("unchecked")
    private void stubPage(SkillExecutionLog... rows) {
        List<SkillExecutionLog> content = List.of(rows);
        Page<SkillExecutionLog> page = new PageImpl<>(content, PageRequest.of(0, 10), content.size());
        when(logRepository.findByRequirementId(eq(1001L), any(Pageable.class))).thenReturn(page);
    }

    @Test
    void failedRowExposesHumanReadableMessage() {
        stubPage(row("FAILED", "AI_UPSTREAM_5XX",
                "{\"errorCode\":\"AI_UPSTREAM_5XX\",\"message\":\"模型服务异常（HTTP 503），已自动重试仍失败\"}"));

        PageVO<AiExecutionVO> page = service.page(1001L, null, null, 1, 10);
        AiExecutionVO vo = page.records().get(0);

        assertEquals("AI_UPSTREAM_5XX", vo.errorCode(), "枚举名保持不变，机器判据不能动");
        // 整句相等只证明「两边一样」；这条再判「这是不是一句能读的话」——
        // 种子字面量与期望字面量在同一个文件里，一起被编码坏掉时 equals 仍绿。
        com.bank.aird.support.TextInvariants.assertReadable(vo.errorMessage(), "失败行的 errorMessage");
        assertEquals("模型服务异常（HTTP 503），已自动重试仍失败", vo.errorMessage(),
                "人话原因必须透出，否则运维只能翻日志");
    }

    @Test
    void successRowHasNoErrorMessage() {
        stubPage(row(AiRunRecorder.STATUS_SUCCESS, null,
                "{\"parseLevel\":1,\"needsHumanConfirm\":false,\"finishReason\":\"stop\"}"));

        AiExecutionVO vo = service.page(1001L, null, null, 1, 10).records().get(0);

        assertNull(vo.errorMessage(), "成功行不能凭空有失败原因（前端会误报红）");
    }

    @Test
    void failedRowWithoutStoredMessageStillSerializes() {
        // 老数据（v1.2 之前写入的失败行）result_json 里可能没有 message 字段，不能因此 500
        stubPage(row("FAILED", "AI_TIMEOUT", "{\"errorCode\":\"AI_TIMEOUT\"}"));

        AiExecutionVO vo = service.page(1001L, null, null, 1, 10).records().get(0);

        assertEquals("AI_TIMEOUT", vo.errorCode());
        assertNull(vo.errorMessage(), "没有存量原因就如实为 null，不编造");
    }

    @Test
    void brokenResultJsonDoesNotBreakListing() {
        // exec_result_json 被历史数据写坏时，列表仍要可用（errorMessage 退化为 null）
        stubPage(row("FAILED", "AI_BAD_REQUEST", "这不是 JSON"));

        PageVO<AiExecutionVO> page = service.page(1001L, null, null, 1, 10);

        assertNotNull(page.records(), "坏数据不能把整个列表拖挂");
        assertEquals(1, page.records().size());
        assertNull(page.records().get(0).errorMessage());
    }
}
