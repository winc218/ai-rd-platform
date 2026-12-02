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
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A7 的前置能力：版本启停（AC1–AC4）与换版（AC5–AC6）。
 *
 * <p>这组用例守的不是"两个端点能返回 200"，而是三件容易做错的事：</p>
 * <ol>
 *   <li><b>必须允许停用"正被 defaultVersion 指向"的版本</b>（AC3）。A7 的场景就是
 *       「固定版本被停用 → 阻断」；若这里图省事禁止了，那个场景永远造不出来，
 *       A7 的整条判据都会变成无法验证的空话。</li>
 *   <li><b>必须禁止停用最后一个启用版本</b>（AC4）。放过去的话，下一次装配会撞上
 *       「没有启用中的版本」——那不是 A7 的文案，用户看不到"是我刚停掉的"这层因果。</li>
 *   <li><b>换版只能换到 ENABLED 版本</b>（AC6）。换到停用版本等于当场把下一次装配打断，
 *       而用户以为自己在"修好它"。</li>
 * </ol>
 */
@SpringBootTest
class SkillVersionOpsTest {

    @Autowired
    private SkillService skillService;
    @Autowired
    private SkillRepository skillRepository;
    @Autowired
    private SkillVersionRepository skillVersionRepository;
    @Autowired
    private IdGenerator idGenerator;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final String BODY_V1 = "你是需求解析助手 v1。";
    private static final String BODY_V2 = "你是需求解析助手 v2。";

    private Skill skill;
    private SkillVersion v1;
    private SkillVersion v2;

    @BeforeEach
    void setUp() {
        skill = new Skill();
        skill.setId(idGenerator.nextId());
        skill.setSkillCode("version-ops-" + skill.getId());
        skill.setName("版本运维测试技能");
        skill.setStage(SkillStageEnum.SPEC_GENERATE);
        skill.setEnabled(true);
        skill.setIsDefault(false);
        skill.setSort(96);
        skill.setDefaultVersion("1.0.0");
        skill.setLatestVersion("2.0.0");
        skill.setCreatedAt(Instant.now());
        skill.setUpdatedAt(Instant.now());
        skillRepository.save(skill);

        v1 = saveVersion("1.0.0", BODY_V1);
        v2 = saveVersion("2.0.0", BODY_V2);
    }

    // ---------- AC1 / AC2：启停与恢复 ----------

    @Test
    @DisplayName("AC1 停用非默认版本 → DISABLED，且不阻断下次装配")
    void disableNonDefaultVersion() {
        Map<String, Object> r = skillService.setVersionStatus(skill.getId(), v2.getId(), false, 1L, "安平台");

        assertEquals("DISABLED", r.get("status"));
        assertEquals(Boolean.FALSE, r.get("blockedNextRun"),
                "停的不是默认版本，不该提示会阻断");
        assertEquals("DISABLED", reloadVersion(v2.getId()).getStatus(), "必须真的落库，不能只改内存");
    }

    @Test
    @DisplayName("AC2 停用后恢复 → ENABLED，可再次被选中")
    void restoreDisabledVersion() {
        skillService.setVersionStatus(skill.getId(), v2.getId(), false, 1L, "安平台");
        Map<String, Object> r = skillService.setVersionStatus(skill.getId(), v2.getId(), true, 1L, "安平台");

        assertEquals("ENABLED", r.get("status"));
        assertEquals("ENABLED", reloadVersion(v2.getId()).getStatus());

        // 恢复之后换到它，必须能换（证明恢复不是"改了个标志位但其实没用"）
        Map<String, Object> swapped = skillService.setDefaultVersion(skill.getId(), "2.0.0", 1L, "安平台");
        assertEquals(Boolean.TRUE, swapped.get("changed"));
    }

    @Test
    @DisplayName("AC3 停用默认版本 → 允许，但回执必须告知下次装配会阻断")
    void disablingDefaultVersionIsAllowedButFlagged() {
        Map<String, Object> r = skillService.setVersionStatus(skill.getId(), v1.getId(), false, 1L, "安平台");

        assertEquals("DISABLED", r.get("status"));
        assertEquals(Boolean.TRUE, r.get("blockedNextRun"),
                "停的正是默认版本，必须让操作者在当下就知道后果，而不是等下一个需求跑挂");
    }

    @Test
    @DisplayName("AC4 只剩一个启用版本时停用它 → 409，且不落库")
    void cannotDisableLastEnabledVersion() {
        skillService.setVersionStatus(skill.getId(), v2.getId(), false, 1L, "安平台");

        BusinessException e = assertThrows(BusinessException.class,
                () -> skillService.setVersionStatus(skill.getId(), v1.getId(), false, 1L, "安平台"));

        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("只剩这一个启用版本"),
                "文案要说清原因，不能只说'不允许'：" + e.getMessage());
        assertEquals("ENABLED", reloadVersion(v1.getId()).getStatus(),
                "被拒时不得改动状态——409 必须是真的没执行");
    }

    @Test
    @DisplayName("幂等：重复停用同一版本不重复写审计")
    void repeatedDisableIsIdempotent() {
        skillService.setVersionStatus(skill.getId(), v2.getId(), false, 1L, "安平台");
        int auditAfterFirst = countAudit();
        Map<String, Object> again = skillService.setVersionStatus(skill.getId(), v2.getId(), false, 1L, "安平台");

        assertEquals(Boolean.FALSE, again.get("changed"), "第二次不该报告'改了'");
        assertEquals(auditAfterFirst, countAudit(), "重复点击不该在审计里刷出'改了但没改'");
    }

    // ---------- AC5 / AC6：换版 ----------

    @Test
    @DisplayName("AC5 换版到启用版本 → defaultVersion 变更，返回改前值")
    void switchDefaultVersion() {
        Map<String, Object> r = skillService.setDefaultVersion(skill.getId(), "2.0.0", 1L, "安平台");

        assertEquals("1.0.0", r.get("previousVersion"), "必须返回改前版本，否则事后说不清改之前是什么");
        assertEquals("2.0.0", r.get("defaultVersion"));
        assertEquals(Boolean.TRUE, r.get("changed"));
        assertEquals("2.0.0", skillRepository.findById(skill.getId()).orElseThrow().getDefaultVersion(),
                "必须落库");
    }

    @Test
    @DisplayName("AC6 换版到停用版本 → 409，文案指向【恢复版本】")
    void cannotSwitchToDisabledVersion() {
        skillService.setVersionStatus(skill.getId(), v2.getId(), false, 1L, "安平台");

        BusinessException e = assertThrows(BusinessException.class,
                () -> skillService.setDefaultVersion(skill.getId(), "2.0.0", 1L, "安平台"));

        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("已停用"), "必须说明原因：" + e.getMessage());
        assertTrue(e.getMessage().contains("恢复版本"),
                "要给出真实出路（恢复版本），而不是只说'不能选'：" + e.getMessage());
        assertEquals("1.0.0", skillRepository.findById(skill.getId()).orElseThrow().getDefaultVersion(),
                "被拒时不得改动");
    }

    @Test
    @DisplayName("AC6b 换版到不存在的版本 → 409，不写库")
    void cannotSwitchToUnknownVersion() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> skillService.setDefaultVersion(skill.getId(), "9.9.9", 1L, "安平台"));

        assertEquals(409, e.getCode());
        assertEquals("1.0.0", skillRepository.findById(skill.getId()).orElseThrow().getDefaultVersion());
    }

    @Test
    @DisplayName("AC6c 换版到当前已是的版本 → changed=false，不写审计")
    void switchingToSameVersionIsNoop() {
        int before = countAudit();
        Map<String, Object> r = skillService.setDefaultVersion(skill.getId(), "1.0.0", 1L, "安平台");

        assertEquals(Boolean.FALSE, r.get("changed"));
        assertEquals(before, countAudit());
    }

    @Test
    @DisplayName("版本必须属于该 Skill：url 上两个 id 各自合法但不相配 → 404")
    void versionMustBelongToSkill() {
        Skill other = new Skill();
        other.setId(idGenerator.nextId());
        other.setSkillCode("version-ops-other-" + other.getId());
        other.setName("另一条技能");
        other.setStage(SkillStageEnum.SPEC_GENERATE);
        other.setEnabled(true);
        other.setIsDefault(false);
        other.setSort(95);
        other.setCreatedAt(Instant.now());
        other.setUpdatedAt(Instant.now());
        skillRepository.save(other);

        BusinessException e = assertThrows(BusinessException.class,
                () -> skillService.setVersionStatus(other.getId(), v1.getId(), false, 1L, "安平台"));

        assertEquals(404, e.getCode(), "不能顺手改掉别人的版本");
        assertEquals("ENABLED", reloadVersion(v1.getId()).getStatus());
    }

    // ---------- helpers ----------

    private SkillVersion saveVersion(String version, String body) {
        SkillVersion v = new SkillVersion();
        v.setId(idGenerator.nextId());
        v.setSkillId(skill.getId());
        v.setVersion(version);
        v.setStatus("ENABLED");
        v.setPromptTemplate(body);
        v.setContentSha256(SkillContentHash.sha256(body));
        v.setTemplateSha256(SkillContentHash.sha256(body));
        skillVersionRepository.save(v);
        return v;
    }

    private SkillVersion reloadVersion(Long id) {
        return skillVersionRepository.findById(id).orElseThrow();
    }

    private int countAudit() {
        Integer n = jdbcTemplate.queryForObject(
                "select count(*) from audit_log where action in ('SKILL_VERSION_STATUS','SKILL_DEFAULT_VERSION')",
                Integer.class);
        return n == null ? 0 : n;
    }
}
