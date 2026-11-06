package com.bank.aird.service.repo;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.dto.repo.RepoModuleRequest;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoProfile;
import com.bank.aird.entity.RepoProfileDraft;
import com.bank.aird.enums.DraftStatus;
import com.bank.aird.enums.ProfileSource;
import com.bank.aird.enums.RepoType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 档案草拟 + 人工确认：草稿 PENDING → 确认后 humanConfirmed=true / version 递增 / contentSha256 非空；
 * 确认后草稿置 CONFIRMED；重复确认版本累加。
 */
@SpringBootTest
@Transactional
class RepoProfileGeneratorTest {

    @Autowired
    private RepoService repoService;
    @Autowired
    private RepoModuleService repoModuleService;
    @Autowired
    private RepoProfileGenerator profileGenerator;

    private Repo newRepo(String key) {
        return repoService.create(new RepoCreateRequest("订单服务后端", key,
                "http://gitlab.intra/order/" + key + ".git", null, "main",
                "订单支付服务", "Java17", RepoType.BACKEND, "TOKEN", null, null));
    }

    @Test
    void draftThenConfirm() {
        Repo repo = newRepo("prof-key");
        repoModuleService.create(repo.getId(),
                new RepoModuleRequest("order/pay", "支付模块", "订单支付处理", null, "order", 0));

        RepoProfileDraft draft = profileGenerator.generateDraft(repo.getId());
        assertEquals(DraftStatus.PENDING, draft.getStatus());
        assertNotNull(draft.getDraftJson());
        assertNotNull(profileGenerator.currentDraft(repo.getId()));
        assertNull(profileGenerator.activeProfile(repo.getId()));

        RepoProfile profile = profileGenerator.confirm(repo.getId(), draft.getId(), null, 1L);
        assertTrue(profile.getHumanConfirmed());
        assertEquals(1, profile.getVersion());
        assertNotNull(profile.getContentSha256());
        assertEquals(ProfileSource.AI_DRAFTED, profile.getSource());
        assertEquals(1L, profile.getConfirmedBy());

        // 确认后无待确认草稿，且已存在权威档案
        assertNull(profileGenerator.currentDraft(repo.getId()));
        assertNotNull(profileGenerator.activeProfile(repo.getId()));
    }

    @Test
    void confirmWithEditedContentIsManualAndVersionIncrements() {
        Repo repo = newRepo("prof-edit");
        RepoProfileDraft draft = profileGenerator.generateDraft(repo.getId());
        RepoProfile v1 = profileGenerator.confirm(repo.getId(), draft.getId(), null, 1L);

        RepoProfileDraft draft2 = profileGenerator.generateDraft(repo.getId());
        assertEquals(v1.getId(), draft2.getBasedOnProfileId());
        Map<String, Object> edited = Map.of(
                "responsibility", "订单支付+结算服务",
                "architectureNotes", "分层：controller/service/repository");
        RepoProfile v2 = profileGenerator.confirm(repo.getId(), draft2.getId(), edited, 2L);

        assertEquals(2, v2.getVersion());
        assertEquals(ProfileSource.MANUAL, v2.getSource());
        assertEquals("订单支付+结算服务", v2.getResponsibility());
        assertEquals("分层：controller/service/repository", v2.getArchitectureNotes());
        assertFalse(v1.getContentSha256().equals(v2.getContentSha256()));
        assertEquals(2L, v2.getConfirmedBy());
    }

    @Test
    void confirmWithoutDraftRejected() {
        Repo repo = newRepo("prof-none");
        assertThrows(BusinessException.class, () -> profileGenerator.confirm(repo.getId(), null, null, 1L));
    }
}
