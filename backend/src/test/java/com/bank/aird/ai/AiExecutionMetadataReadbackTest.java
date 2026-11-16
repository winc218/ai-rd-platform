package com.bank.aird.ai;

import com.bank.aird.dto.ai.AiExecutionVO;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.repository.SkillRepository;
import com.bank.aird.repository.SkillVersionRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 写进 {@code exec_result_json} 的元数据，读侧必须能读回来。
 *
 * <p><b>为什么要有这个类</b>：{@code RealAiGateway} 从 {@code 1de49be} 起把
 * {@code specVersion} 与 {@code retried} 写进 {@code exec_result_json}
 * （{@code RealAiGateway.java:494/:497}），但 {@code AiExecutionVO} 的 26 个字段里没有它们，
 * 读侧 {@code AiRunQueryService.toVo} 也只消费 {@code needsHumanConfirm} 与 {@code message} 两个键。
 * 结果：这两件事<b>当次 HTTP 响应里有、刷新页面后没了</b>——写的人说了，读的人没转述。</p>
 *
 * <p><b>三态口径与 {@code needsHumanConfirm} 同款</b>：键缺失 = 不知道 → {@code null}，
 * 不是 {@code 0}、不是 {@code false}。{@code specVersion} 补 0 会让前端显示「评的是 v0」，
 * {@code retried} 补 false 会让「没记」变成「确认没重试过」。</p>
 */
class AiExecutionMetadataReadbackTest {

    private final SkillExecutionLogRepository logRepository = mock(SkillExecutionLogRepository.class);
    private final SkillRepository skillRepository = mock(SkillRepository.class);
    private final SkillVersionRepository skillVersionRepository = mock(SkillVersionRepository.class);

    private final AiRunQueryService service = new AiRunQueryService(
            logRepository, skillRepository, skillVersionRepository);

    private static SkillExecutionLog row(String execResultJson) {
        SkillExecutionLog r = new SkillExecutionLog();
        r.setId(1L);
        r.setRequirementId(1001L);
        r.setStage("SPEC_REVIEW");
        r.setAiMode("REAL");
        r.setExecStatus(AiRunRecorder.STATUS_SUCCESS);
        r.setModelName("deepseek-flash");
        r.setLatencyMs(1000);
        r.setStartedAt(Instant.parse("2026-11-16T00:00:00Z"));
        r.setFinishedAt(Instant.parse("2026-11-16T00:00:01Z"));
        r.setExecResultJson(execResultJson);
        r.setParseLevelState(AiThreeState.APPLIED);
        r.setRound(0);
        return r;
    }

    private void stub(SkillExecutionLog r) {
        when(logRepository.findById(1L)).thenReturn(Optional.of(r));
    }

    // ---------- ① 契约：字段必须存在且是包装类型 ----------

    @Test
    @DisplayName("V1 VO 必须有 specVersion(Integer) 与 retried(Boolean)——基本类型会把「不知道」压成 0/false")
    void voMustCarrySpecVersionAndRetriedAsBoxedTypes() throws Exception {
        Set<String> names = Arrays.stream(AiExecutionVO.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .collect(Collectors.toSet());
        assertTrue(names.contains("specVersion"),
                "缺 specVersion → 「这条预评审意见评的是哪一版需规」刷新后看不到。实际字段=" + names);
        assertTrue(names.contains("retried"),
                "缺 retried → 「这条产物是不是重试后才拿到的」刷新后看不到。实际字段=" + names);

        assertEquals(Integer.class, componentType("specVersion"),
                "specVersion 必须是 Integer：0 不是「不知道」，是指着 v0");
        assertEquals(Boolean.class, componentType("retried"),
                "retried 必须是 Boolean：false 的意思是「确认没重试过」，与「没记」是两件事");
    }

    private static Class<?> componentType(String name) {
        return Arrays.stream(AiExecutionVO.class.getRecordComponents())
                .filter(c -> c.getName().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("AiExecutionVO 没有 " + name + " 字段"))
                .getType();
    }

    // ---------- ② 读侧：写了就要读得回来 ----------

    @Test
    @DisplayName("R1 detail：exec_result_json 里有 specVersion=3 → VO.specVersion=3")
    void specVersionReadBack() {
        stub(row("{\"specVersion\":3,\"needsHumanConfirm\":false}"));
        assertEquals(Integer.valueOf(3), service.detail(1L).specVersion(),
                "RealAiGateway.java:497 写进去了，读侧不转述就等于没写");
    }

    @Test
    @DisplayName("R2 detail：键缺失 → specVersion=null（不补 0）")
    void specVersionMissingIsNull() {
        stub(row("{\"needsHumanConfirm\":false}"));
        assertNull(service.detail(1L).specVersion(),
                "补 0 会让界面显示「评的是 v0」，那是编出来的版本号");
    }

    @Test
    @DisplayName("R3 detail：retried=true → VO.retried=TRUE")
    void retriedTrueReadBack() {
        stub(row("{\"retried\":true,\"needsHumanConfirm\":false}"));
        assertEquals(Boolean.TRUE, service.detail(1L).retried(),
                "RealAiGateway.java:494 写进去了");
    }

    @Test
    @DisplayName("R4 detail：retried=false → VO.retried=FALSE（显式 false 与键缺失必须分得开）")
    void retriedFalseReadBack() {
        stub(row("{\"retried\":false,\"needsHumanConfirm\":false}"));
        assertEquals(Boolean.FALSE, service.detail(1L).retried(),
                "显式 false = 知道、没重试；与 null（不知道）不是一回事");
    }

    @Test
    @DisplayName("R5 detail：两个键都缺失 → 都是 null（不许压成 false/0）")
    void bothMissingAreNull() {
        stub(row("{\"needsHumanConfirm\":false}"));
        AiExecutionVO vo = service.detail(1L);
        assertNull(vo.specVersion(), "没写就是不知道");
        assertNull(vo.retried(), "没写就是不知道，不是「没重试过」");
    }

    // ---------- ③ 列表页也要带（刷新后看的就是列表） ----------

    @Test
    @DisplayName("R6 page：列表项同样带 specVersion 与 retried——它们是元数据不是大字段，不该只在详情里")
    void listCarriesMetadataToo() {
        // 注意：page() 内部的 PageRequest 带 Sort（AiRunQueryService.java:125），
        // 桩用 PageRequest.of(0,20) 不带 Sort 时 PageRequest.equals 不相等 → 返回 null → NPE。
        when(logRepository.findByRequirementId(1001L,
                org.springframework.data.domain.PageRequest.of(0, 20,
                        org.springframework.data.domain.Sort.by(
                                org.springframework.data.domain.Sort.Direction.DESC, "id"))))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(
                        row("{\"specVersion\":5,\"retried\":true,\"needsHumanConfirm\":false}"))));

        AiExecutionVO vo = service.page(1001L, null, null, 1, 20).records().get(0);

        assertEquals(Integer.valueOf(5), vo.specVersion(),
                "列表与详情对同一条行必须给出同一组事实");
        assertEquals(Boolean.TRUE, vo.retried());
    }

    private static void assertTrue(boolean condition, String message) {
        org.junit.jupiter.api.Assertions.assertTrue(condition, message);
    }
}
