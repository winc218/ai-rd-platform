package com.bank.aird.service;

import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.Skill;
import com.bank.aird.entity.SkillVersion;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.repository.SkillRepository;
import com.bank.aird.repository.SkillVersionRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>演示数据与提示词不许替平台声称「做过它没做的事」</b>（B3）。
 *
 * <p>两类问题，性质不同但同源：</p>
 * <ol>
 *   <li><b>演示数据多产一个指标</b>：{@code MockAiService} 原来在接口测试产物里产
 *       {@code apiCoverage} 并写「接口覆盖率 100%」。客户已拍板<b>接口覆盖率本期不接入、不作判定项</b>
 *       （⑦ 降级为「用例无失败」），演示里还产它，等于给客户看一个平台根本没有的东西——
 *       而且与同一份报告里「本期未接入（平台无采集通道）」自相矛盾。</li>
 *   <li><b>Skill 提示词在教模型编</b>：{@code UNIT_TEST_VERIFY} 写着「执行 mvn test + JaCoCo」，
 *       而 PRD 明确<b>平台不执行任何命令、也不产出覆盖率</b>。提示词是直接发给模型的，
 *       模型照着它写出的「已执行」会被当成平台的行为写进报告。</li>
 * </ol>
 *
 * <p><b>为什么断言提示词而不是断言代码字符串</b>：提示词是模型的输入，也就是最终报告口径的源头。
 * 只改注释、只改文档，而 promptTemplate 还是旧句子，线上照样会让模型说「执行过」。</p>
 */
@SpringBootTest
class DemoAndPromptHonestyTest {

    @Autowired
    private MockAiService mockAiService;
    @Autowired
    private SkillRepository skillRepository;
    @Autowired
    private SkillVersionRepository skillVersionRepository;

    private Requirement requirement() {
        Requirement req = new Requirement();
        req.setId(9001L);
        req.setCode("REQ-HONEST-1");
        req.setTitle("账户开立审批流");
        return req;
    }

    private UserStory story() {
        UserStory story = new UserStory();
        story.setId(9101L);
        story.setTitle("开立申请提交");
        return story;
    }

    /** 取某阶段默认技能的最新版提示词（就是送给模型的那段）。 */
    private String promptOf(SkillStageEnum stage) {
        Skill skill = skillRepository.findByStageAndIsDefaultTrue(stage)
                .orElseThrow(() -> new AssertionError("种子数据缺少默认技能：" + stage));
        List<SkillVersion> versions = skillVersionRepository.findBySkillIdOrderByIdDesc(skill.getId());
        assertFalse(versions.isEmpty(), "技能没有版本行：" + stage);
        String prompt = versions.get(0).getPromptTemplate();
        assertTrue(prompt != null && !prompt.isBlank(), "提示词为空：" + stage);
        return prompt;
    }

    // ---------- 一、接口测试产物不再产接口覆盖率 ----------

    @SuppressWarnings("unchecked")
    @Test
    @DisplayName("接口测试产物：metrics 里没有 apiCoverage，detail 里没有「接口覆盖率」")
    void apiTestArtifactDropsApiCoverage() {
        List<Map<String, Object>> files = mockAiService.generateFileResults(
                requirement(), story(), MergedStageEnum.API_CASE_TEST, 1, false);
        assertFalse(files.isEmpty(), "接口测试阶段应产出文件结果");

        for (Map<String, Object> f : files) {
            Map<String, Object> metrics = (Map<String, Object>) f.get("metrics");
            String detail = String.valueOf(f.get("detailText"));

            assertFalse(metrics.containsKey("apiCoverage"),
                    "接口覆盖率本期不接入、不作判定项，演示数据不许产这个键（文件=" + f.get("fileName") + "）");
            assertTrue(metrics.containsKey("caseCount"), "用例数真实可得，要保留：" + metrics);
            assertTrue(metrics.containsKey("passRate"), "通过率真实可得，要保留：" + metrics);
            assertFalse(detail.contains("接口覆盖率"),
                    "文案也不许提接口覆盖率（会与「本期未接入」自相矛盾）：" + detail);
            assertTrue(detail.startsWith("【接口测试】"), "文案前缀保持既有风格：" + detail);
        }
    }

    @Test
    @DisplayName("接口测试产物整串序列化后也不含 apiCoverage / 接口覆盖率（防止换个字段名漏网）")
    void apiTestArtifactHasNoCoverageClaimAnywhere() {
        String json = JsonUtil.toJson(mockAiService.generateFileResults(
                requirement(), story(), MergedStageEnum.API_CASE_TEST, 1, true));
        assertFalse(json.contains("apiCoverage"), "序列化结果里还有 apiCoverage：" + json);
        assertFalse(json.contains("接口覆盖率"), "序列化结果里还有「接口覆盖率」：" + json);
    }

    @Test
    @DisplayName("失败文案要说得具体：N 个用例中 M 个失败 + 用例名与期望/实返")
    void failingApiTestDetailIsSpecific() {
        List<Map<String, Object>> files = mockAiService.generateFileResults(
                requirement(), story(), MergedStageEnum.API_CASE_TEST, 1, true);
        String detail = String.valueOf(files.get(0).get("detailText"));
        assertTrue(detail.contains("个用例中") && detail.contains("个失败"),
                "要点出失败用例数（只说「未通过」等于没说）：" + detail);
        assertTrue(detail.contains("case_") && detail.contains("期望") && detail.contains("实返"),
                "要给出可复现的用例名与期望/实返：" + detail);
    }

    @Test
    @DisplayName("演示需规（③）的验收标准不再承诺「接口测试覆盖率 100%」")
    void specMarkdownDoesNotPromiseApiCoverage() {
        String md = mockAiService.generateSpecMarkdown(requirement());
        assertFalse(md.contains("接口测试覆盖率"),
                "平台没有接口覆盖率采集通道，演示需规里承诺它等于把空白写成成绩：" + md);
        assertTrue(md.contains("接口测试用例无阻断失败"), "⑦ 的真实口径要留下：" + md);
        assertTrue(md.contains("行覆盖率"), "行/分支覆盖率是真实可得的，保留：" + md);
    }

    // ---------- 二、提示词不许声称「执行」（平台不执行任何命令） ----------

    @Test
    @DisplayName("UNIT_TEST_VERIFY 提示词：出现「回传」、不出现「mvn」，并明确「不得推断」")
    void unitTestVerifyPromptDoesNotClaimExecution() {
        String prompt = promptOf(SkillStageEnum.UNIT_TEST_VERIFY);

        assertTrue(prompt.contains("回传"),
                "报告来自开发本机或客户 CICD，必须说「回传」：" + prompt);
        assertFalse(prompt.contains("mvn"),
                "平台不执行任何命令，提示词里不许出现 mvn（模型会照着写成「已执行」）：" + prompt);
        assertFalse(prompt.contains("执行 mvn"), "同上：" + prompt);
        assertTrue(prompt.contains("不得推断"),
                "未收到报告时要有明确纪律，否则模型会拿推断当结论：" + prompt);
    }

    @Test
    @DisplayName("API_TEST 提示词：不再把接口覆盖率当门禁，且明确「不得声称」")
    void apiTestPromptDropsCoverageGate() {
        String prompt = promptOf(SkillStageEnum.API_TEST);

        assertFalse(prompt.contains("判定接口覆盖率 100%"),
                "接口覆盖率本期未接入，不许当门禁项：" + prompt);
        assertTrue(prompt.contains("failures=0") || prompt.contains("无阻断失败"),
                "⑦ 的实际口径是「用例无阻断失败」：" + prompt);
        assertTrue(prompt.contains("未接入"),
                "要写明接口覆盖率本期未接入平台采集：" + prompt);
        assertTrue(prompt.contains("不得"),
                "还要禁止模型自行声称达标/未采集（那是另一件事）：" + prompt);
    }

    @Test
    @DisplayName("API_CASE_GENERATE 提示词：不再承诺「全部对外接口」与覆盖率数字")
    void apiCaseGenPromptDoesNotPromiseFullCoverage() {
        String prompt = promptOf(SkillStageEnum.API_CASE_GENERATE);

        assertFalse(prompt.contains("全部对外接口"),
                "平台没有「全部对外接口」的权威清单，承诺它等于造假：" + prompt);
        assertTrue(prompt.contains("不得给出覆盖率数字"),
                "要明说覆盖率数字不产出：" + prompt);
    }

    // ---------- 元断言：这些否定断言要真能抓住旧句子 ----------

    @Test
    @DisplayName("元断言：旧提示词/旧文案确实会被上述断言判红")
    void metaOldWordingWouldBeCaught() {
        String oldUnit = "# 任务\n执行 mvn test + JaCoCo，判定行覆盖率≥90%、分支覆盖率100%、用例通过率100%。";
        assertTrue(oldUnit.contains("mvn"), "子串检查失效（旧提示词抓不到）");
        assertFalse(oldUnit.contains("回传"), "旧提示词确实没有「回传」，断言方向正确");

        String oldApiDetail = "【接口测试】x：接口覆盖率 100%，6 个用例全部通过，无阻断失败。";
        assertTrue(oldApiDetail.contains("接口覆盖率"), "子串检查失效（旧文案抓不到）");
    }
}
