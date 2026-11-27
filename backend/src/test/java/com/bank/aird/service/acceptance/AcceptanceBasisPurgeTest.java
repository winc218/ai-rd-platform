package com.bank.aird.service.acceptance;

import com.bank.aird.dto.acceptance.AcDeclaration;
import com.bank.aird.dto.acceptance.BasisInput;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.PurgeDomainEnum;
import com.bank.aird.repository.AcceptanceBasisRepository;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.AcService;
import com.bank.aird.service.UserStoryService;
import com.bank.aird.support.AcceptanceFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 清除域与级联（设计 §9 T-E 的 E4~E5）。<b>门禁开启上下文</b>（要有依据行才谈得上级联）。
 *
 * <p>E5 守的是"删故事后依据成孤儿"。孤儿行不会让任何请求报错，它只会在下一次
 * "这条依据属于哪条 AC"的查询里静默消失或错配——属于最难被发现的一类脏数据。</p>
 */
@SpringBootTest(properties = "app.acceptance.gate.enabled=true")
@Transactional
class AcceptanceBasisPurgeTest {

    @Autowired
    private AcService acService;
    @Autowired
    private UserStoryService userStoryService;
    @Autowired
    private AcceptanceCriteriaRepository acRepository;
    @Autowired
    private AcceptanceBasisRepository basisRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private JdbcTemplate jdbc;

    private Long operatorId;
    private Requirement requirement;
    private UserStory story;
    private List<AcceptanceCriteria> acs;

    @BeforeEach
    void setUp() {
        operatorId = AcceptanceFixture.user(userRepository, "reqm").getId();
        requirement = AcceptanceFixture.requirement(requirementRepository, "purge");
        story = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "purge");
        acs = List.of(AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "p1"),
                AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "p2"));
        for (AcceptanceCriteria ac : acs) {
            acService.accept(ac.getId(), operatorId, new AcDeclaration(
                    List.of(new BasisInput("MANUAL", null, "验收依据-" + ac.getCode(), null)), null));
        }
        assertEquals(1L, basisRepository.countByAcId(acs.get(0).getId()));
    }

    @Test
    @DisplayName("E4 清除域「需求及全部产物」的表清单包含 acceptance_basis")
    void requirementPurgeDomainIncludesBasisTable() {
        List<String> tables = PurgeDomainEnum.REQUIREMENT.getTables();
        assertTrue(tables.contains("acceptance_basis"),
                "acceptance_basis 必须落在 REQUIREMENT 域：它属于同一条业务事实，"
                        + "不随需求清理就会留下永远查不到主人的行。当前清单：" + tables);
        assertTrue(tables.indexOf("acceptance_basis") > tables.indexOf("acceptance_criteria"),
                "删除顺序上依据表应在 acceptance_criteria 之后（先删子后删父，避免留下无主的子行）");
    }

    @Test
    @DisplayName("E5 删故事：该故事所有 AC 的依据行一并删除，不留孤儿")
    void deletingStoryCascadesBasis() {
        Long acId = acs.get(0).getId();
        userStoryService.delete(story.getId());

        assertEquals(0L, basisRepository.countByAcId(acId), "删故事必须连带删除其 AC 的依据行");
        assertFalse(acRepository.findById(acId).isPresent(), "AC 本身也应删除");

        Long orphans = jdbc.queryForObject(
                "SELECT COUNT(*) FROM acceptance_basis b "
                        + "WHERE NOT EXISTS (SELECT 1 FROM acceptance_criteria a WHERE a.id = b.ac_id)",
                Long.class);
        assertEquals(0L, orphans, "全库不得存在任何无主依据行（孤儿行会让「这条依据属于谁」永远无解）");
    }
}
