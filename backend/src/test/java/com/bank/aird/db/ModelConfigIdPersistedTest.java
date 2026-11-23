package com.bank.aird.db;

import com.bank.aird.ai.AiCallContext;
import com.bank.aird.ai.AiErrorCode;
import com.bank.aird.ai.AiMode;
import com.bank.aird.ai.AiRunMeta;
import com.bank.aird.ai.AiRunRecorder;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * <b>留痕必须记住「这次调用用的是哪条模型配置」</b>，成功行与失败行都一样。
 *
 * <p><b>缺陷（第 11 处同型）</b>：V23 建了
 * {@code skill_execution_log.model_config_id} 列，实体也加了
 * {@code @Column(name = "model_config_id") private Long modelConfigId}，
 * 但全仓 {@code grep -rn "setModelConfigId"} = <b>0</b>——列和字段都在，中间没有一段代码
 * 把它们连起来。{@code RealAiGateway.CallOutcome} 的第 3 个分量 {@code ModelConfig config}
 * 同样从引入那天起就没被读过（{@code out.config} = 0）。载体备好了，没人接。</p>
 *
 * <p><b>为什么后果不只是「少一列」</b>：模型名不足以定位一次调用——Mock 配置与真实网关
 * 可以同名不同 baseUrl，两条真实配置也可以同 model 不同 key/超时。只有
 * {@code modelName} 时，事后无法回答「这条留痕到底是哪条配置产生的」。</p>
 *
 * <p><b>本类为什么走真库</b>：写侧断言只能证明「我调用了 setter」，证明不了
 * 「这个值能进那一列」。这里真的落库、再用 SQL 读回来——中间少一环（实体没映射、
 * 列名笔误、迁移没加）都会红。三态在这里也要分开：</p>
 * <ul>
 *   <li>真实调用成功行：必须有配置 id；</li>
 *   <li>真实调用失败行：同样必须有（{@code invoke()} 的两个 catch 里 {@code cfg} 在作用域内）；</li>
 *   <li>Mock 行：<b>允许是 null</b>——Mock 压根没有模型配置，这一档的 null 是「不适用」，
 *       不是「忘了写」。</li>
 * </ul>
 */
@SpringBootTest
class ModelConfigIdPersistedTest {

    private static final String TABLE = "skill_execution_log";

    private static final long REQ_SUCCESS = 920_000_000_000_001L;
    private static final long REQ_FAILURE = 920_000_000_000_002L;
    private static final long REQ_NO_CONFIG = 920_000_000_000_003L;

    /** 本次调用真实用的配置 id（真实库里由 model_config 主键给出，这里只验接线）。 */
    private static final long CONFIG_ID = 9001L;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AiRunRecorder recorder;

    private AiCallContext ctx(long requirementId) {
        return AiCallContext.of(SkillStageEnum.REQUIREMENT_REVIEW,
                MergedStageEnum.REQUIREMENT_REVIEW, requirementId);
    }

    /** 真实调用（拿到响应）的元数据：配置 id 必须有值。 */
    private AiRunMeta realMeta(long configId) {
        return new AiRunMeta(null, AiMode.REAL, "deepseek-flash", "req_review", "1.0.0",
                1200L, 100, 50, "stop", Instant.now().minusMillis(1200), configId);
    }

    private Long readModelConfigId(Long runId) {
        return jdbc.queryForObject(
                "SELECT model_config_id FROM " + TABLE + " WHERE id = ?", Long.class, runId);
    }

    @Test
    @DisplayName("成功留痕：库里 model_config_id 必须等于本次真实使用的配置 id")
    void successRowPersistsModelConfigId() {
        Long runId = recorder.recordSuccess(ctx(REQ_SUCCESS), null, realMeta(CONFIG_ID),
                "{\"ok\":true}", AiRunRecorder.STATUS_SUCCESS, Map.of("parseLevel", 2));
        assertNotNull(runId, "成功留痕必须落库");

        assertEquals(Long.valueOf(CONFIG_ID), readModelConfigId(runId),
                "配置 id 已经随 meta 走到记录器，落库却是 null —— 载体备好了没人接");
    }

    @Test
    @DisplayName("失败留痕：库里 model_config_id 也必须等于本次使用的配置 id（不许只接成功那半）")
    void failureRowPersistsModelConfigId() {
        Long runId = recorder.recordFailure(ctx(REQ_FAILURE), null, AiErrorCode.AI_OUTPUT_INVALID,
                "模型输出无法解析为约定结构", 1500L, Instant.now().minusMillis(1500),
                realMeta(CONFIG_ID));
        assertNotNull(runId, "失败留痕必须落库");

        assertEquals(Long.valueOf(CONFIG_ID), readModelConfigId(runId),
                "失败行同样是「知道用了哪条配置」的——只接成功路径时这条会红");
    }

    @Test
    @DisplayName("Mock 行：没有模型配置，这一档落 null 是「不适用」，不许编一个 id 出来")
    void mockRowWithoutConfigStaysNull() {
        Long runId = recorder.recordSuccess(ctx(REQ_NO_CONFIG), null,
                AiRunMeta.mock("mock-model", 300L), "{}", AiRunRecorder.STATUS_SUCCESS, Map.of());
        assertNotNull(runId);

        assertNull(readModelConfigId(runId),
                "Mock 没有配置可用，这一档的 null 是「不适用」，与「忘了写」必须靠代码区分开");
    }
}
