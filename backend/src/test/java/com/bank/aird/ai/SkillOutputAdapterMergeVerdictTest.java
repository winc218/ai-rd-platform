package com.bank.aird.ai;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 卡点 B 的回归护栏：{@code fileResults} 返回给 AutoLoop 的 files 必须带上评审的逐文件结论。
 *
 * <p><b>为什么需要这个合并</b>：{@code AutoLoopOrchestrator} 的放行判据读的是 files 里每项的
 * {@code passed}（{@code !Boolean.TRUE.equals(fr.get("passed"))} → 未达标）。但这个 files
 * 来自<b>生成侧</b>响应，{@code e2e_code_generate/SKILL.md} 的 {@code files[]} 只有
 * {@code fileName/changeType/content/storyRefs/taskRefs}，<b>没有 passed</b>。
 * 评审侧的 per-file {@code passed} 落在 verdict 的 {@code files[]} 里，两者此前没有任何合并点，
 * 于是真实模式下 {@code passed} 恒 null → 每轮都判「未达标」→ 重试到上限阻断，
 * 用户看到的是「代码质量不过」，实际是字段没合上。</p>
 *
 * <p>合并规则（每一条都有对应断言）：</p>
 * <ol>
 *   <li>按 {@code fileName} 精确匹配，命中则把评审侧 {@code passed/score/detailText/issues} 并入。</li>
 *   <li>评审侧未提及的生成侧文件，<b>保持 {@code passed} 缺失</b>（不补 true 也不补 false），
 *       让上游继续 fail-closed，同时 warn 一条——「模型漏评」是必须让人看见的事实。</li>
 *   <li>评审侧多出来、生成侧没有的 fileName 只 warn，不往结果里塞。</li>
 *   <li>不改入参、幂等；verdict 为空/null 时原样返回（保持上游行为不变）。</li>
 * </ol>
 */
class SkillOutputAdapterMergeVerdictTest {

    /** 生成侧：SKILL e2e_code_generate 原样的 files[]（没有 passed）。 */
    private static List<Map<String, Object>> genFiles(String... names) {
        List<Map<String, Object>> files = new ArrayList<>();
        for (String n : names) {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("fileName", n);
            f.put("changeType", "CREATE");
            f.put("content", "// " + n);
            f.put("storyRefs", List.of("S-1"));
            f.put("taskRefs", List.of("T-1"));
            files.add(f);
        }
        return files;
    }

    /** 评审侧：SKILL e2e_code_review 的 files[] + 顶层 overallPassed。 */
    private static Map<String, Object> verdict(boolean overallPassed, Map<String, Boolean> filePassed) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("overallPassed", overallPassed);
        List<Map<String, Object>> files = new ArrayList<>();
        for (Map.Entry<String, Boolean> e : filePassed.entrySet()) {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("fileName", e.getKey());
            f.put("passed", e.getValue());
            f.put("score", e.getValue() ? 95 : 40);
            f.put("detailText", e.getValue() ? "实现符合预期" : "缺少边界校验");
            files.add(f);
        }
        v.put("files", files);
        return v;
    }

    @Test
    void reviewedPassedIsMergedIntoGeneratedFile() {
        List<Map<String, Object>> files = genFiles("A.java");
        Map<String, Object> v = verdict(true, Map.of("A.java", true));

        List<Map<String, Object>> merged = SkillOutputAdapter.mergeFileVerdicts(files, v);

        assertNotNull(merged);
        assertEquals(1, merged.size());
        // 卡点 B 的命门：AutoLoop 读的就是这个键
        assertEquals(Boolean.TRUE, merged.get(0).get("passed"),
                "评审通过必须合并进生成侧 files，否则 AutoLoop 恒判未达标（卡点 B）");
        assertEquals(95, merged.get(0).get("score"));
        assertEquals("实现符合预期", merged.get(0).get("detailText"));
    }

    @Test
    void reviewedFailureIsMergedAsFalseNotDropped() {
        List<Map<String, Object>> files = genFiles("A.java");
        List<Map<String, Object>> merged = SkillOutputAdapter.mergeFileVerdicts(
                files, verdict(false, Map.of("A.java", false)));

        assertEquals(Boolean.FALSE, merged.get(0).get("passed"),
                "评审明确不通过必须原样合并成 false，不能因 falsy 被丢掉");
    }

    @Test
    void generatedFileMissingFromReviewKeepsPassedAbsent() {
        List<Map<String, Object>> files = genFiles("A.java", "B.java");
        List<Map<String, Object>> merged = SkillOutputAdapter.mergeFileVerdicts(
                files, verdict(true, Map.of("A.java", true)));

        assertEquals(Boolean.TRUE, merged.get(0).get("passed"));
        assertNull(merged.get(1).get("passed"),
                "模型漏评 B.java 时必须保持 passed 缺失，让上游继续 fail-closed；"
                        + "补 true 是假通过，补 false 是假不通过");
        // 模拟 AutoLoopOrchestrator.java:122 的判据，确认它会因此阻断
        boolean allPassed = true;
        for (Map<String, Object> fr : merged) {
            if (!Boolean.TRUE.equals(fr.get("passed"))) {
                allPassed = false;
            }
        }
        assertFalse(allPassed, "存在漏评文件时 allPassed 必须为 false");
    }

    @Test
    void reviewFileAbsentFromGenerationIsNotAppended() {
        List<Map<String, Object>> files = genFiles("A.java");
        List<Map<String, Object>> merged = SkillOutputAdapter.mergeFileVerdicts(
                files, verdict(true, Map.of("A.java", true, "Ghost.java", true)));

        assertEquals(1, merged.size(), "评审侧多出来的文件名不能凭空塞进结果里");
        assertEquals("A.java", merged.get(0).get("fileName"));
    }

    @Test
    void matchingIsByNormalizedNameNotByPosition() {
        // 顺序故意不一致，且其中一条只有 path（靠 normalizeFileNames 已补过 fileName）
        List<Map<String, Object>> files = genFiles("B.java", "A.java");
        List<Map<String, Object>> merged = SkillOutputAdapter.mergeFileVerdicts(
                files, verdict(false, Map.of("A.java", true, "B.java", false)));

        assertEquals(Boolean.FALSE, merged.get(0).get("passed"), "B.java 在评审里是 false");
        assertEquals(Boolean.TRUE, merged.get(1).get("passed"), "A.java 在评审里是 true");
    }

    @Test
    void mergeDoesNotMutateInputs() {
        List<Map<String, Object>> files = genFiles("A.java");
        Map<String, Object> v = verdict(true, Map.of("A.java", true));

        SkillOutputAdapter.mergeFileVerdicts(files, v);

        assertNull(files.get(0).get("passed"), "不得修改入参（上游可能还在用同一份对象）");
        assertEquals(1, ((List<?>) v.get("files")).size());
    }

    @Test
    void nullOrEmptyVerdictKeepsFilesUntouched() {
        List<Map<String, Object>> files = genFiles("A.java");
        assertNull(SkillOutputAdapter.mergeFileVerdicts(files, null).get(0).get("passed"));
        assertNull(SkillOutputAdapter.mergeFileVerdicts(files, Map.of()).get(0).get("passed"));
    }

    @Test
    void handlesNullAndEmptyInputs() {
        assertNotNull(SkillOutputAdapter.mergeFileVerdicts(new ArrayList<>(), verdict(true, Map.of())));
        assertTrue(SkillOutputAdapter.mergeFileVerdicts(new ArrayList<>(), verdict(true, Map.of())).isEmpty());
        assertNull(SkillOutputAdapter.mergeFileVerdicts(null, verdict(true, Map.of())));
    }

    @Test
    void verdictIssuesAreMergedForArtifactRow() {
        // ArtifactResultService.upsertAll 读 detailText/issues/score —— 不合并的话 artifact 行是空的
        Map<String, Object> v = verdict(false, Map.of("A.java", false));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> vFiles = (List<Map<String, Object>>) v.get("files");
        vFiles.get(0).put("issues", List.of(Map.of("severity", "Major", "detailText", "缺少空值校验")));

        List<Map<String, Object>> merged = SkillOutputAdapter.mergeFileVerdicts(genFiles("A.java"), v);

        assertNotNull(merged.get(0).get("issues"), "逐文件 issues 必须合并，否则 artifact 行看不到问题");
    }

    @Test
    void unchangedWhenReviewHasNoPerFileList() {
        // 有的模型只在顶层给 overallPassed，per-file files 缺失：此时不该凭空编造逐文件结论
        List<Map<String, Object>> files = genFiles("A.java", "B.java");
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("overallPassed", true);
        v.put("summary", "整体通过");

        List<Map<String, Object>> merged = SkillOutputAdapter.mergeFileVerdicts(files, v);

        assertEquals(2, merged.size());
        assertNull(merged.get(0).get("passed"),
                "没有逐文件结论时不得用 overallPassed 覆盖每一项——那会把「整体通过」放大成"
                        + "「每个文件都通过」，是造数据");
    }

    @Test
    void matchesWhenGenerationUsesPathAndReviewUsesFileName() {
        // 真实场景：新旧 SKILL 版本混用，生成侧给 path、评审侧给 fileName
        Map<String, Object> gen = new LinkedHashMap<>();
        gen.put("path", "src/main/java/A.java");
        gen.put("content", "class A {}");
        List<Map<String, Object>> files = new ArrayList<>();
        files.add(gen);

        List<Map<String, Object>> merged = SkillOutputAdapter.mergeFileVerdicts(
                files, verdict(true, Map.of("src/main/java/A.java", true)));

        assertEquals(Boolean.TRUE, merged.get(0).get("passed"),
                "生成侧只有 path、评审侧给 fileName 时，两边兜底成同名后必须能匹配上；"
                        + "匹配不上会静默判成未达标");
        assertEquals(95, merged.get(0).get("score"), "命中后 score 也要合并");
    }

    @Test
    void matchesWhenReviewUsesPathAndGenerationUsesFileName() {
        // 反方向：评审侧退回旧 schema 给 path
        Map<String, Object> revFile = new LinkedHashMap<>();
        revFile.put("path", "src/main/java/A.java");
        revFile.put("passed", true);
        revFile.put("score", 88);
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("overallPassed", true);
        v.put("files", List.of(revFile));

        List<Map<String, Object>> merged = SkillOutputAdapter.mergeFileVerdicts(
                genFiles("src/main/java/A.java"), v);

        assertEquals(Boolean.TRUE, merged.get(0).get("passed"));
        assertEquals(88, merged.get(0).get("score"));
    }

    @Test
    void namelessEntriesAreNotMatchedByPosition() {
        // 两边都没名字：不许按序号硬配（猜错就是给错文件发通过）
        Map<String, Object> gen = new LinkedHashMap<>();
        gen.put("content", "class A {}");
        List<Map<String, Object>> files = new ArrayList<>();
        files.add(gen);

        Map<String, Object> revFile = new LinkedHashMap<>();
        revFile.put("content", "whatever");
        revFile.put("passed", true);
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("files", List.of(revFile));

        List<Map<String, Object>> merged = SkillOutputAdapter.mergeFileVerdicts(files, v);

        assertNull(merged.get(0).get("passed"),
                "双方都没有可识别文件名时不得按位置配对——那等于用顺序猜文件身份");
    }
}
