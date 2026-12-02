package com.bank.aird.ai;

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A7 的核心：指定版本不可用时<b>必须阻断</b>，不许静默换一条顶上（AC7 + AC8）。
 *
 * <p>这条判据的价值在于它守的是<b>一个已经存在过的错误行为</b>：旧实现在
 * "指定版本缺失/非 ENABLED"时回退到最新启用版本，只把 {@code fallback=true} 写进
 * {@code ai_run} 留痕。用户会在一个自己没选过的版本上跑完整个阶段，事后无从察觉。</p>
 *
 * <p>所以本类的断言不能只写"抛异常了"——必须同时断言<b>没有返回另一个版本</b>。
 * 若实现退回"回退最新版"，{@code resolveVersion} 会正常返回 v2 而不抛，
 * 第一条断言就会红。这正是本类存在的意义。</p>
 */
@SpringBootTest
class SkillVersionResolveTest {

    @Autowired
    private PromptAssembler assembler;
    @Autowired
    private SkillRepository skillRepository;
    @Autowired
    private SkillVersionRepository skillVersionRepository;
    @Autowired
    private IdGenerator idGenerator;

    private static final String BODY = "你是需求解析助手。";

    private Skill skill;
    private SkillVersion v1;
    private SkillVersion v2;

    @BeforeEach
    void setUp() {
        skill = new Skill();
        skill.setId(idGenerator.nextId());
        skill.setSkillCode("version-resolve-" + skill.getId());
        skill.setName("版本定位测试技能");
        skill.setStage(SkillStageEnum.SPEC_GENERATE);
        skill.setEnabled(true);
        // 刻意不设 isDefault：本类只验"给定 skill 之后选哪个版本"，不碰每阶段唯一默认的约束
        skill.setIsDefault(false);
        skill.setSort(94);
        skill.setDefaultVersion("1.0.0");
        skill.setLatestVersion("2.0.0");
        skill.setCreatedAt(Instant.now());
        skill.setUpdatedAt(Instant.now());
        skillRepository.save(skill);

        v1 = saveVersion("1.0.0");
        v2 = saveVersion("2.0.0");
    }

    @Test
    @DisplayName("AC7 默认版本被停用 → 抛错阻断，绝不悄悄用最新版")
    void disabledDefaultVersionBlocksInsteadOfFallingBack() {
        v1.setStatus("DISABLED");
        skillVersionRepository.save(v1);

        AiSkillMissingException e = assertThrows(AiSkillMissingException.class,
                () -> assembler.resolveVersion(skill, SkillStageEnum.SPEC_GENERATE),
                "默认版本被停用必须阻断。这里若没抛异常，说明实现退回了「静默回退最新版」——"
                        + "那正是 A7 要废掉的行为");

        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("v1.0.0"),
                "必须指出是哪个版本不可用：" + e.getMessage());
    }

    @Test
    @DisplayName("AC8 阻断文案同时给出【换版】与【恢复版本】两个动作，且不承诺已回退")
    void blockMessageOffersBothRealActions() {
        v1.setStatus("DISABLED");
        skillVersionRepository.save(v1);

        String msg = assertThrows(AiSkillMissingException.class,
                () -> assembler.resolveVersion(skill, SkillStageEnum.SPEC_GENERATE)).getMessage();

        assertTrue(msg.contains("换版"), "必须给出换版这条路：" + msg);
        assertTrue(msg.contains("恢复版本"), "必须给出恢复版本这条路（否则停用就是单向门）：" + msg);

        // 反向：不许出现"已经替你换好了"这类假承诺——那会让用户以为不用做任何事
        assertFalse(msg.contains("已自动") || msg.contains("已回退") || msg.contains("已使用最新"),
                "不许宣称系统自己做了决定，实际用户需要做选择：" + msg);
    }

    @Test
    @DisplayName("默认版本指向一个不存在的版本 → 阻断，而不是回退")
    void missingDefaultVersionBlocks() {
        skill.setDefaultVersion("9.9.9");
        skillRepository.save(skill);

        AiSkillMissingException e = assertThrows(AiSkillMissingException.class,
                () -> assembler.resolveVersion(skill, SkillStageEnum.SPEC_GENERATE));

        assertTrue(e.getMessage().contains("9.9.9"), "要点名是哪个版本：" + e.getMessage());
        assertTrue(e.getMessage().contains("换版"), "版本不存在只能换版，文案必须指这条路：" + e.getMessage());
    }

    @Test
    @DisplayName("指定版本存在且启用 → 选它，不受 latestVersion 影响")
    void picksConfiguredVersionNotLatest() {
        SkillVersion picked = assembler.resolveVersion(skill, SkillStageEnum.SPEC_GENERATE);

        assertEquals(v1.getId(), picked.getId(),
                "defaultVersion 是 1.0.0，就必须用 1.0.0；选了别的说明版本配置形同虚设");
    }

    @Test
    @DisplayName("换版之后选中的版本随之改变（换版不是只改了个字段）")
    void switchingDefaultVersionTakesEffect() {
        skill.setDefaultVersion("2.0.0");
        skillRepository.save(skill);

        SkillVersion picked = assembler.resolveVersion(skill, SkillStageEnum.SPEC_GENERATE);

        assertEquals(v2.getId(), picked.getId(), "换了默认版本，装配就必须用新版本");
    }

    @Test
    @DisplayName("压根没指定任何版本（两个字段皆空）→ 仍取最新启用版本，不报错")
    void fallsBackWhenNothingConfigured() {
        skill.setDefaultVersion(null);
        skill.setLatestVersion(null);
        skillRepository.save(skill);

        SkillVersion picked = assembler.resolveVersion(skill, SkillStageEnum.SPEC_GENERATE);

        assertEquals(v2.getId(), picked.getId(),
                "「没指定」与「指定的版本不可用」是两回事：前者兜底取最新，后者必须阻断");
    }

    @Test
    @DisplayName("所有版本都被停用 → 报「没有启用中的版本」，不是 A7 那条文案")
    void allVersionsDisabledHasItsOwnMessage() {
        skill.setDefaultVersion(null);
        skill.setLatestVersion(null);
        skillRepository.save(skill);
        v1.setStatus("DISABLED");
        v2.setStatus("DISABLED");
        skillVersionRepository.save(v1);
        skillVersionRepository.save(v2);

        AiSkillMissingException e = assertThrows(AiSkillMissingException.class,
                () -> assembler.resolveVersion(skill, SkillStageEnum.SPEC_GENERATE));

        assertTrue(e.getMessage().contains("没有启用中的版本"), "应落到这条兜底文案：" + e.getMessage());
        assertFalse(e.getMessage().contains("恢复版本"),
                "这条不是 A7 场景（没有指定版本），不该混用两个动作的文案，否则用户会去找一个对不上的按钮："
                        + e.getMessage());
    }

    private SkillVersion saveVersion(String version) {
        SkillVersion v = new SkillVersion();
        v.setId(idGenerator.nextId());
        v.setSkillId(skill.getId());
        v.setVersion(version);
        v.setStatus("ENABLED");
        v.setPromptTemplate(BODY + version);
        v.setContentSha256(SkillContentHash.sha256(BODY + version));
        v.setTemplateSha256(SkillContentHash.sha256(BODY + version));
        skillVersionRepository.save(v);
        return v;
    }
}
