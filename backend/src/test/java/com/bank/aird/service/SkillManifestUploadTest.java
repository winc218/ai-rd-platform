package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.Skill;
import com.bank.aird.repository.SkillRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 上传入口的清单校验 + 版本详情可见性（端到端走 {@link SkillService}）。
 *
 * <p><b>这条用例要钉死两件「只差一行代码就会退化」的事</b>：</p>
 * <ol>
 *   <li><b>拒绝必须发生在落库之前</b>。把 {@code validate} 放在 {@code skillRepository.save()}
 *       之后，接口照样返回 400，但库里已经躺了一个空壳 Skill —— 用户重试必撞 409「编码已存在」，
 *       而且没有任何地方说明它为什么在那儿。所以断言不止「抛 400」，还要断言
 *       {@code existsBySkillCode(code)} 仍为 false。</li>
 *   <li><b>版本详情必须能看见结构化清单</b>。{@code versionsOf} 若继续只回平铺的
 *       {@code frontMatter} 字符串，前端就只能把 {@code provides: [...]} 原样糊在屏幕上，
 *       等于没做。所以断言的是 {@code manifest} 里 provides/outputs/requires 的**逐项值**。</li>
 * </ol>
 */
@SpringBootTest
@Transactional
class SkillManifestUploadTest {

    @Autowired
    private SkillService skillService;

    @Autowired
    private SkillRepository skillRepository;

    /** 唯一编码：@Transactional 回滚挡不住「同一 nanoTime 两次」，加个自增前缀更稳。 */
    private static int seq = 0;

    private static synchronized String uniqueCode(String tag) {
        seq += 1;
        return "manifest-test-" + tag + "-" + System.nanoTime() + "-" + seq;
    }

    private static String md(String frontMatter) {
        return "---\n" + frontMatter + "\n---\n\n# 角色\n你是测试技能。\n";
    }

    // ------------------------------------------------------------
    // 判据 1：缺 provides → 400，且库里一条都不留
    // ------------------------------------------------------------

    @Test
    @DisplayName("判据1 上传缺 provides 的 SKILL.md：400，且 Skill 未被落库")
    void uploadWithoutProvidesIsRejectedBeforePersist() {
        String code = uniqueCode("missing");
        String markdown = md("name: 缺清单技能\n"
                + "stage: CODE_GENERATE\n"
                + "version: 1.0.0\n"
                + "outputs:\n"
                + "  - name: test-report\n"
                + "    type: markdown\n");

        BusinessException e = assertThrows(BusinessException.class,
                () -> skillService.upload(code, markdown, null, "tester"));

        assertEquals(400, e.getCode(), "缺清单是用户输入问题，必须是 400");
        assertTrue(e.getMessage().contains("provides"),
                "400 文案必须点出缺的是 provides，实际：" + e.getMessage());
        assertFalse(e.getMessage().contains("\n"),
                "文案必须单行（前端走全局 message.error，换行会被压成一片），实际：" + e.getMessage());

        assertFalse(skillRepository.existsBySkillCode(code),
                "拒绝必须发生在 save() 之前：库里不许留下空壳 Skill（否则重试撞 409 且无解释）");
    }

    // ------------------------------------------------------------
    // 判据 2：provides: [] → 400（最像"填了"的假数据，端到端也要拦）
    // ------------------------------------------------------------

    /**
     * 空列表是最危险的一类假数据：用户确实写了 {@code provides:} 这一行，
     * 看着"填过了"，但平台一个能力都读不到。只测「缺键」会漏掉这一整类。
     */
    @Test
    @DisplayName("判据2 上传 provides: [] 空列表：400，且 Skill 未被落库")
    void uploadWithEmptyProvidesIsRejectedBeforePersist() {
        String code = uniqueCode("empty");
        String markdown = md("name: 空清单技能\n"
                + "stage: CODE_GENERATE\n"
                + "version: 1.0.0\n"
                + "provides: []\n"
                + "outputs: [测试报告(markdown)]\n");

        BusinessException e = assertThrows(BusinessException.class,
                () -> skillService.upload(code, markdown, null, "tester"));

        assertEquals(400, e.getCode(), "空清单必须 400");
        assertTrue(e.getMessage().contains("provides"),
                "400 文案必须点出 provides，实际：" + e.getMessage());
        assertFalse(e.getMessage().contains("\n"),
                "文案必须单行（全局 toast 会压掉换行），实际：" + e.getMessage());
        assertFalse(skillRepository.existsBySkillCode(code),
                "拒绝必须发生在 save() 之前：空清单也不许留下空壳 Skill");
    }

    // ------------------------------------------------------------
    // 判据 3：合法清单 → 版本详情里 manifest 逐项可见
    // ------------------------------------------------------------

    @Test
    @DisplayName("判据2 上传合法清单：versionsOf 的 manifest 里 provides/outputs/requires 逐项可见")
    void uploadWithManifestIsVisibleInVersionDetail() {
        String code = uniqueCode("ok");
        String markdown = md("name: 清单完整技能\n"
                + "stage: CODE_GENERATE\n"
                + "version: 1.0.0\n"
                + "description: 用于验证清单落库\n"
                + "provides:\n"
                + "  - 断言引擎\n"
                + "  - 用例生成\n"
                + "outputs:\n"
                + "  - name: test-report\n"
                + "    type: markdown\n"
                + "  - name: coverage-summary\n"
                + "    type: json\n"
                + "requires: [git, maven]\n"
                + "inputs:\n"
                + "  - 需求条目\n"
                + "apiRange: \">=1.0 <2.0\"\n");

        Skill skill = skillService.upload(code, markdown, null, "tester");

        List<Map<String, Object>> versions = skillService.versionsOf(skill.getId());
        assertEquals(1, versions.size(), "上传应产生恰好一个版本");

        Map<String, Object> version = versions.get(0);
        Object manifestRaw = version.get("manifest");
        Map<?, ?> manifest = assertInstanceOf(Map.class, manifestRaw,
                "版本详情必须返回结构化 manifest（前端靠它分组展示，靠 frontMatter 字符串做不到）");

        // 标量也必须在（否则前端拿不到阶段/版本做标题）
        assertEquals("清单完整技能", manifest.get("name"));
        assertEquals("CODE_GENERATE", manifest.get("stage"));
        assertEquals("1.0.0", manifest.get("version"));

        List<?> provides = assertInstanceOf(List.class, manifest.get("provides"));
        assertEquals(List.of("断言引擎", "用例生成"), provides,
                "provides 必须逐项等于声明，实际：" + provides);

        List<?> outputs = assertInstanceOf(List.class, manifest.get("outputs"));
        assertEquals(2, outputs.size(), "outputs 应有两项，实际：" + outputs);
        Map<?, ?> firstOutput = assertInstanceOf(Map.class, outputs.get(0));
        assertEquals("test-report", firstOutput.get("name"));
        assertEquals("markdown", firstOutput.get("type"));

        List<?> requires = assertInstanceOf(List.class, manifest.get("requires"));
        assertTrue(requires.contains("git"), "requires 必须含 git，实际：" + requires);

        // 兼容位：老字段 frontMatter 必须还在（前端/历史数据仍按字符串读）
        assertTrue(version.containsKey("frontMatter"),
                "frontMatter 字符串必须保留（前端与历史数据兼容位）");
        assertTrue(String.valueOf(version.get("frontMatter")).contains("provides"),
                "frontMatter 里应能读到 provides 原文，实际：" + version.get("frontMatter"));
    }
}
