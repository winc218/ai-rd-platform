package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * AC 状态规则：澄清两态；验收确认独立记录且不改澄清态；故事未全澄清时验收被拒绝。
 */
@SpringBootTest
@Transactional
class AcServiceTest {

    @Autowired
    private AcService acService;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserStoryService userStoryService;

    private UserStory anyStoryWithAcs() {
        return userStoryRepository.findAll().stream()
                .filter(s -> !acService.listByStory(s.getId()).isEmpty())
                .findFirst().orElseThrow();
    }

    @Test
    void acceptRejectedWhenNotAllClarified() {
        UserStory story = anyStoryWithAcs();
        List<AcceptanceCriteria> acs = acService.listByStory(story.getId());
        assertTrue(acs.stream().anyMatch(a -> a.getStatus() == AcStatus.NOT_CLARIFIED));
        assertThrows(BusinessException.class, () -> acService.accept(acs.get(0).getId(), 1L));
    }

    @Test
    void acceptAfterAllClarifiedKeepsClarifyStatusIndependent() {
        UserStory story = anyStoryWithAcs();
        List<AcceptanceCriteria> acs = acService.listByStory(story.getId());
        for (AcceptanceCriteria ac : acs) {
            acService.clarify(ac.getId(), true, 1L);
        }
        assertTrue(userStoryService.isAllAcClarified(story.getId()));

        AcceptanceCriteria accepted = acService.accept(acs.get(0).getId(), 1L);
        assertEquals(AcStatus.CLARIFIED, accepted.getStatus());
        assertNotNull(accepted.getAcceptedBy());
        assertNotNull(accepted.getAcceptedAt());

        // 取消澄清不影响验收记录（两字段互相独立）
        AcceptanceCriteria unclarified = acService.clarify(acs.get(0).getId(), false, 1L);
        assertEquals(AcStatus.NOT_CLARIFIED, unclarified.getStatus());
        assertNotNull(unclarified.getAcceptedBy());
    }

    @Test
    void storyStatusFollowsAllAcClarified() {
        UserStory story = anyStoryWithAcs();
        assertFalse(userStoryService.isAllAcClarified(story.getId()));
        for (AcceptanceCriteria ac : acService.listByStory(story.getId())) {
            acService.clarify(ac.getId(), true, 1L);
        }
        assertTrue(userStoryService.isAllAcClarified(story.getId()));
    }
}
