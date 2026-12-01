package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.dto.claim.ClaimDetailVO;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Repo;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.service.MrReviewNoteService;
import com.bank.aird.service.claim.CodeGenClaimService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * MR approval webhook 端点（接口 64）：复用既有 secret fail-closed 校验，不得放松。
 */
class GitLabMrWebhookControllerTest {

    private CodeGenClaimService codeGenClaimService;
    private MrReviewNoteService mrReviewNoteService;
    private RepoRepository repoRepository;
    private GitLabConfig gitLabConfig;
    private GitLabMrWebhookController controller;

    @BeforeEach
    void setUp() {
        codeGenClaimService = mock(CodeGenClaimService.class);
        mrReviewNoteService = mock(MrReviewNoteService.class);
        repoRepository = mock(RepoRepository.class);
        gitLabConfig = new GitLabConfig();
        controller = new GitLabMrWebhookController(codeGenClaimService, mrReviewNoteService,
                repoRepository, gitLabConfig);
    }

    @Test
    void unconfiguredSecretRejectsWith403() {
        gitLabConfig.setWebhookSecret("");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> controller.mrApproval("any-token", Map.of("repo_id", 1L, "mr_iid", 1)));
        assertEquals(403, ex.getCode());
        verifyNoInteractions(codeGenClaimService);
    }

    @Test
    void missingTokenRejectsWith403() {
        gitLabConfig.setWebhookSecret("sec");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> controller.mrApproval(null, Map.of("repo_id", 1L, "mr_iid", 1)));
        assertEquals(403, ex.getCode());
        verifyNoInteractions(codeGenClaimService);
    }

    @Test
    void wrongTokenRejectsWith403() {
        gitLabConfig.setWebhookSecret("sec");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> controller.mrApproval("bad", Map.of("repo_id", 1L, "mr_iid", 1)));
        assertEquals(403, ex.getCode());
        verifyNoInteractions(codeGenClaimService);
    }

    @Test
    void unconfiguredSecretRejectsNoteEventBeforeAnyParsing() {
        gitLabConfig.setWebhookSecret("");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> controller.mrApproval("any-token", Map.of("object_kind", "note",
                        "object_attributes", Map.of("note", "x", "noteable_type", "MergeRequest"))));
        assertEquals(403, ex.getCode(), "note 事件同样 fail-closed：secret 未配置即拒");
        verifyNoInteractions(mrReviewNoteService);
        verifyNoInteractions(codeGenClaimService);
    }

    @Test
    void noteEventGoesToReviewNoteServiceNotClaimService() {
        gitLabConfig.setWebhookSecret("sec");
        when(mrReviewNoteService.ingestFromWebhook(any()))
                .thenReturn(new MrReviewNoteService.IngestResult(1, 1, 0, null));

        ApiResponse<?> resp = controller.mrApproval("sec", Map.of("object_kind", "note",
                "object_attributes", Map.of("id", 1, "note", "x", "noteable_type", "MergeRequest")));

        assertEquals(0, resp.code());
        verify(mrReviewNoteService).ingestFromWebhook(any());
        verifyNoInteractions(codeGenClaimService);
    }

    @Test
    void correctTokenWithExplicitRepoTriggersClaim() {
        gitLabConfig.setWebhookSecret("sec");
        when(codeGenClaimService.onMrApprovalEvent(eq(7L), eq("3"), any()))
                .thenReturn(ClaimDetailVO.of(new CodeGenTask(), null, null, null, null));

        ApiResponse<?> resp = controller.mrApproval("sec",
                Map.of("repo_id", 7L, "mr_iid", 3));

        assertEquals(0, resp.code());
        verify(codeGenClaimService).onMrApprovalEvent(eq(7L), eq("3"), any());
    }

    @Test
    void projectIdResolvesRepoThenTriggersClaim() {
        gitLabConfig.setWebhookSecret("sec");
        Repo repo = new Repo();
        repo.setId(5L);
        when(repoRepository.findFirstByProjectId("99")).thenReturn(Optional.of(repo));
        when(codeGenClaimService.onMrApprovalEvent(eq(5L), eq("12"), any()))
                .thenReturn(ClaimDetailVO.of(new CodeGenTask(), null, null, null, null));

        ApiResponse<?> resp = controller.mrApproval("sec",
                Map.of("project", Map.of("id", 99), "object_attributes", Map.of("iid", 12)));

        assertEquals(0, resp.code());
        verify(codeGenClaimService).onMrApprovalEvent(eq(5L), eq("12"), any());
    }
}
