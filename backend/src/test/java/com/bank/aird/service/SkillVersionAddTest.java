package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Skill;
import com.bank.aird.entity.SkillVersion;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.repository.SkillRepository;
import com.bank.aird.repository.SkillVersionRepository;
import com.bank.aird.service.skill.SkillContentHash;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 追加版本（A7 的必要前置）。
 *
 * <p>为什么这条比它看起来重要：{@code POST /skills} 对已存在的编码一律 409，所以它不能用来加版本。
 * 没有本端点，每条 Skill 永远只有一个版本——「换版」没有对象，「停用某个版本」也必然被
 * "只剩一个启用版本"拦住。真机核对时 11 条 Skill 全部只有一个版本，就是这么来的。</p>
 *
 * <p>本类最关键的一条是 <b>defaultVersion 不许动</b>：上传即上线意味着用户没有机会在新提示词
 * 生效前核对它，而 A7 的价值正在「换版需确认」。</p>
 */
@SpringBootTest
class SkillVersionAddTest {

    @Autowired
    private SkillService skillService;
    @Autowired
    private SkillRepository skillRepository;
    @Autowired
    private SkillVersionRepository skillVersionRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Skill skill;

    @BeforeEach
    void setUp() {
        skill = new Skill();
        skill.setId(idGenerator.nextId());
        skill.setSkillCode("version-add-" + skill.getId());
        skill.setName("追加版本测试技能");
        skill.setStage(SkillStageEnum.SPEC_GENERATE);
        skill.setEnabled(true);
        skill.setIsDefault(false);
        skill.setSort(92);
        skill.setDefaultVersion("1.0.0");
        skill.setLatestVersion("1.0.0");
        skill.setCreatedAt(Instant.now());
        skill.setUpdatedAt(Instant.now());
        skillRepository.save(skill);

        SkillVersion v1 = new SkillVersion();
        v1.setId(idGenerator.nextId());
        v1.setSkillId(skill.getId());
        v1.setVersion("1.0.0");
        v1.setStatus("ENABLED");
        v1.setPromptTemplate("你是需求解析助手 v1。");
        v1.setContentSha256(SkillContentHash.sha256("你是需求解析助手 v1。"));
        v1.setTemplateSha256(SkillContentHash.sha256("你是需求解析助手 v1。"));
        skillVersionRepository.save(v1);
    }

    @Test
    @DisplayName("追加版本成功：版本数 +1、latestVersion 变、defaultVersion 不动")
    void addVersionSucceedsWithoutTouchingDefault() {
        Map<String, Object> r = skillService.addVersion(skill.getId(), skillMd("1.1.0", "SPEC_GENERATE"), 1L, "安平台");

        assertEquals("1.1.0", r.get("version"));
        assertEquals("1.1.0", r.get("latestVersion"));
        assertEquals(Boolean.FALSE, r.get("defaultChanged"));
        assertEquals(2, skillVersionRepository.findBySkillIdOrderByIdDesc(skill.getId()).size(),
                "必须真的多一个版本");

        Skill after = skillRepository.findById(skill.getId()).orElseThrow();
        assertEquals("1.1.0", after.getLatestVersion(), "latestVersion 应指向新上传的版本");
        assertEquals("1.0.0", after.getDefaultVersion(),
                "上传不等于生效：默认版本必须保持不变，否则用户没有机会核对新提示词");
    }

    @Test
    @DisplayName("追加之后可以用换版切到新版本（闭环成立）")
    void newVersionCanBeSwitchedTo() {
        skillService.addVersion(skill.getId(), skillMd("1.1.0", "SPEC_GENERATE"), 1L, "安平台");

        Map<String, Object> swapped = skillService.setDefaultVersion(skill.getId(), "1.1.0", 1L, "安平台");

        assertEquals(Boolean.TRUE, swapped.get("changed"));
        assertEquals("1.1.0", skillRepository.findById(skill.getId()).orElseThrow().getDefaultVersion());
    }

    @Test
    @DisplayName("版本号重复 → 409，且不产生新行")
    void duplicateVersionRejected() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> skillService.addVersion(skill.getId(), skillMd("1.0.0", "SPEC_GENERATE"), 1L, "安平台"));

        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("已有版本"), "要说清是版本号重复：" + e.getMessage());
        assertEquals(1, skillVersionRepository.findBySkillIdOrderByIdDesc(skill.getId()).size());
    }

    @Test
    @DisplayName("SKILL.md 未声明 version → 400，且不兜底成 1.0.0")
    void missingVersionRejected() {
        String md = """
                ---
                name: 追加版本测试
                stage: SPEC_GENERATE
                provides:
                  - 需求解析
                outputs:
                  - 结构化字段
                ---
                你是需求解析助手。
                """;

        BusinessException e = assertThrows(BusinessException.class,
                () -> skillService.addVersion(skill.getId(), md, 1L, "安平台"));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("version"), "要点名缺的是 version：" + e.getMessage());
    }

    @Test
    @DisplayName("SKILL.md 声明的阶段与 Skill 不一致 → 400（追加改不了绑定阶段）")
    void stageMismatchRejected() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> skillService.addVersion(skill.getId(), skillMd("1.1.0", "CODE_GENERATE"), 1L, "安平台"));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("移动分组"), "要指出真正的出路：" + e.getMessage());
        assertEquals(1, skillVersionRepository.findBySkillIdOrderByIdDesc(skill.getId()).size(),
                "被拒时不得落库");
    }

    @Test
    @DisplayName("缺 provides/outputs → 400（与新建上传同一套校验，不放宽）")
    void manifestWithoutCapabilitiesRejected() {
        String md = """
                ---
                name: 只有名字
                stage: SPEC_GENERATE
                version: 1.1.0
                ---
                你是需求解析助手。
                """;

        BusinessException e = assertThrows(BusinessException.class,
                () -> skillService.addVersion(skill.getId(), md, 1L, "安平台"));

        assertEquals(400, e.getCode());
    }

    private String skillMd(String version, String stage) {
        return """
                ---
                name: 追加版本测试
                description: 用于验证追加版本
                stage: %s
                version: %s
                provides:
                  - 需求解析
                outputs:
                  - 结构化字段
                ---
                你是需求解析助手 %s。
                """.formatted(stage, version, version);
    }
}
