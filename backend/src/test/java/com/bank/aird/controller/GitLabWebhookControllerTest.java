package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.dto.repo.ChangeLogVO;
import com.bank.aird.entity.RepoMemoryChangeLog;
import com.bank.aird.service.GitLabSyncService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Webhook 端点 fail-closed token 校验（对齐 07 §5.3，修复 P1-1）。
 *
 * <p>覆盖 4 种情形：①secret 未配置→403；②token 缺失→403；③token 错误→403；④token 正确→正常触发。
 * 另覆盖：mock 模式下仍需校验（webhook 属外部输入，与出站 mock 无关）。</p>
 */
class GitLabWebhookControllerTest {

    private GitLabSyncService gitLabSyncService;
    private GitLabConfig gitLabConfig;
    private GitLabWebhookController controller;

    @BeforeEach
    void setUp() {
        gitLabSyncService = mock(GitLabSyncService.class);
        gitLabConfig = new GitLabConfig();
        controller = new GitLabWebhookController(gitLabSyncService, gitLabConfig);
    }

    /** ① secret 未配置（空白）→ 直接 403，且不触发任何索引动作。 */
    @Test
    void unconfiguredSecretRejectsWith403() {
        gitLabConfig.setWebhookSecret("");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> controller.push(1L, "any-token", Map.<String, Object>of()));
        assertEquals(403, ex.getCode());
        verifyNoInteractions(gitLabSyncService);
    }

    /** ② secret 已配置但 token 缺失 → 403。 */
    @Test
    void missingTokenRejectsWith403() {
        gitLabConfig.setWebhookSecret("s3cr3t-token");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> controller.push(1L, null, Map.<String, Object>of()));
        assertEquals(403, ex.getCode());
        verifyNoInteractions(gitLabSyncService);
    }

    /** ③ secret 已配置但 token 错误 → 403。 */
    @Test
    void wrongTokenRejectsWith403() {
        gitLabConfig.setWebhookSecret("s3cr3t-token");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> controller.push(1L, "wrong-token", Map.<String, Object>of()));
        assertEquals(403, ex.getCode());
        verifyNoInteractions(gitLabSyncService);
    }

    /** ④ token 正确 → 校验通过，正常触发增量索引。 */
    @Test
    void correctTokenTriggersIndexing() {
        gitLabConfig.setWebhookSecret("s3cr3t-token");
        when(gitLabSyncService.handlePushEvent(eq(7L), any())).thenReturn(new RepoMemoryChangeLog());

        ApiResponse<ChangeLogVO> resp = controller.push(7L, "s3cr3t-token",
                Map.of("ref", "refs/heads/main"));

        assertEquals(0, resp.code());
        verify(gitLabSyncService).handlePushEvent(eq(7L), any());
    }

    /** 不得绕过：mock 模式下 secret 未配置仍应 403（webhook 属外部输入，与出站 mock 无关）。 */
    @Test
    void mockModeStillEnforcesToken() {
        gitLabConfig.setMock(true);
        gitLabConfig.setWebhookSecret("");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> controller.push(1L, "any-token", Map.<String, Object>of()));
        assertEquals(403, ex.getCode());
        verifyNoInteractions(gitLabSyncService);
    }
}
