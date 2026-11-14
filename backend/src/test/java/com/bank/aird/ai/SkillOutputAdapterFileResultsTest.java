package com.bank.aird.ai;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>⑤⑥⑦ 生成侧：SKILL 契约 → 平台契约 的归一化</b>（v1.2 卡点 B / 第六个坑）。
 *
 * <p><b>真实缺陷</b>：SKILL {@code e2e_code_generate/SKILL.md:63} 要求文件项字段是
 * {@code fileName/changeType/content/storyRefs/taskRefs}，而平台内置 Schema
 * （{@code AiOutputSchemas.fileResultsSchema()}）要求 {@code path/content/language}。
 * 同一条 prompt 里两套字段名并存，模型给哪个都能自圆其说。</p>
 *
 * <p>下游 {@code ArtifactResultService.upsertAll} 只读 {@code fileName}，且
 * {@code artifact_result.file_name VARCHAR(256) NOT NULL}（{@code V1__init.sql:372}）+
 * 唯一键 {@code uk_artifact(...file_name)}（{@code :379}）。所以模型若按平台旧 Schema
 * 只给 {@code path}，落库时 {@code fileName=null} 会<b>直接撞非空约束炸 500</b>。</p>
 *
 * <p><b>修法</b>：在 {@code upsertAll} 之前做兜底归一化，
 * {@code fileName} → {@code path} → {@code unknown-<index>}，绝不允许 null/空白。</p>
 */
class SkillOutputAdapterFileResultsTest {

    @Test
    void fileNameFromPathWhenModelFollowsPlatformSchema() {
        // 模型按平台旧 Schema 输出：只有 path，没有 fileName
        String raw = """
                {"files":[{"path":"src/main/java/com/bank/gen/PayService.java",
                           "content":"class PayService {}",
                           "language":"java"}]}""";

        List<Map<String, Object>> result = SkillOutputAdapter.toFileResults(raw);

        assertNotNull(result, "能解析时必须返回列表");
        assertEquals(1, result.size());
        assertEquals("src/main/java/com/bank/gen/PayService.java", result.get(0).get("fileName"),
                "path 必须兜底成 fileName，否则落库撞 file_name NOT NULL");
    }

    @Test
    void keepsSkillFileNameAsIs() {
        // 模型按 SKILL 契约输出：本来就有 fileName
        String raw = """
                {"files":[{"fileName":"src/main/java/com/bank/gen/NotifyService.java",
                           "changeType":"CREATE",
                           "content":"class NotifyService {}",
                           "storyRefs":["US-1"],"taskRefs":["T-1"]}]}""";

        List<Map<String, Object>> result = SkillOutputAdapter.toFileResults(raw);

        assertNotNull(result);
        assertEquals("src/main/java/com/bank/gen/NotifyService.java", result.get(0).get("fileName"));
    }

    @Test
    void fileNameFallsBackToUnknownIndexWhenBothMissing() {
        // 两个字段都没有 → 用带下标的占位名，绝不返回 null/空白
        String raw = """
                {"files":[{"content":"class A {}"},{"path":"   ","content":"class B {}"}]}""";

        List<Map<String, Object>> result = SkillOutputAdapter.toFileResults(raw);

        assertNotNull(result);
        assertEquals(2, result.size());
        assertEquals("unknown-0", result.get(0).get("fileName"));
        assertEquals("unknown-1", result.get(1).get("fileName"),
                "path 是空白串也算缺失，必须兜底");
        for (Map<String, Object> f : result) {
            String name = String.valueOf(f.get("fileName"));
            assertTrue(name != null && !name.isBlank(), "归一化后不允许 null/空白 fileName");
        }
    }

    @Test
    void mapsSkillChangeTypeIntoMetricsAndKeepsPassedAbsent() {
        // SKILL 生成契约没有 metrics/detailText/passed，适配层不改写内容、也不编造通过
        String raw = """
                {"files":[{"fileName":"a.java","changeType":"CREATE","content":"x"}]}""";

        List<Map<String, Object>> result = SkillOutputAdapter.toFileResults(raw);

        assertNotNull(result);
        Map<String, Object> f = result.get(0);
        assertEquals("x", f.get("content"), "content 原样保留");
        assertNull(f.get("passed"), "生成侧不编造 passed（由评审侧决定）");
    }

    @Test
    void returnsNullWhenOutputNotParsable() {
        // 解析不了要返回 null，由调用方 fail-closed，不能静默返回空列表冒充成功
        assertNull(SkillOutputAdapter.toFileResults("这不是 JSON"));
        assertNull(SkillOutputAdapter.toFileResults(""));
        assertNull(SkillOutputAdapter.toFileResults(null));
    }

    @Test
    void returnsNullWhenFilesMissingOrNotArray() {
        assertNull(SkillOutputAdapter.toFileResults("{\"summary\":\"没有 files\"}"),
                "缺 files 数组属于不可用输出");
        assertNull(SkillOutputAdapter.toFileResults("{\"files\":\"不是数组\"}"));
    }

    @Test
    void acceptsFencedJsonAndTrailingNoise() {
        String raw = """
                好的，以下是我生成的结果：
                ```json
                {"files":[{"fileName":"ok.java","content":"x"}]}
                ```
                以上。""";

        List<Map<String, Object>> result = SkillOutputAdapter.toFileResults(raw);

        assertNotNull(result, "围栏与前后噪声必须能剥离（与 ④ 适配器同口径）");
        assertEquals("ok.java", result.get(0).get("fileName"));
    }
}
