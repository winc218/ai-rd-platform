package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.entity.RepoMemoryChangeLog;
import com.bank.aird.dto.repo.ChangeLogVO;
import com.bank.aird.service.GitLabSyncService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * GitLab Webhook 回调入口（对齐 07 §9.3 接口 21 / §5.3）。
 *
 * <p>GitLab 回调携带 {@code X-Gitlab-Token} 请求头；<b>fail-closed</b> 校验策略：</p>
 * <ul>
 *   <li>{@code app.gitlab.webhook-secret} 未配置（空白）→ 直接 403 拒绝；</li>
 *   <li>secret 已配置但 {@code X-Gitlab-Token} 缺失 / 不匹配 → 403 拒绝；</li>
 *   <li>校验通过后由 {@link GitLabSyncService#handlePushEvent} 触发仓库记忆增量更新。</li>
 * </ul>
 *
 * <p><b>安全约束</b>：本入口位于 {@code /api/v1/repos/{id}/webhook/**}，已在 SecurityConfig 最小放行
 * （仅放行 webhook 路径，非整个 {@code /api/v1/repos/**}）以豁免 JWT 鉴权，其访问控制完全依赖本 token 校验。
 * 校验与 {@code app.gitlab.mock} 出站 mock 无关：webhook 属外部输入，<b>mock 模式下仍强制校验</b>。</p>
 */
@RestController
@RequestMapping("/api/v1/repos")
public class GitLabWebhookController extends BaseController {

    private final GitLabSyncService gitLabSyncService;
    private final GitLabConfig gitLabConfig;

    public GitLabWebhookController(GitLabSyncService gitLabSyncService, GitLabConfig gitLabConfig) {
        this.gitLabSyncService = gitLabSyncService;
        this.gitLabConfig = gitLabConfig;
    }

    /** 21. GitLab push 回调 → 触发仓库记忆增量更新。 */
    @PostMapping("/{id}/webhook/push")
    public ApiResponse<ChangeLogVO> push(@PathVariable Long id,
                                         @RequestHeader(value = "X-Gitlab-Token", required = false) String token,
                                         @RequestBody(required = false) Map<String, Object> payload) {
        verifyToken(token);
        RepoMemoryChangeLog changeLog = gitLabSyncService.handlePushEvent(id,
                payload == null ? Map.of() : payload);
        return ApiResponse.ok(ChangeLogVO.of(changeLog));
    }

    /**
     * webhook 签名/token 校验（<b>fail-closed</b>：未配置 secret 亦拒绝）。
     *
     * <p>使用 {@link MessageDigest#isEqual} 常量时间比较，避免时序侧信道。
     * 该校验不依赖 {@code app.gitlab.mock}，mock 模式下同样强制。</p>
     */
    private void verifyToken(String token) {
        String secret = gitLabConfig.getWebhookSecret();
        // fail-closed：secret 未配置（null/空白）时一律拒绝，避免 webhook 端点默认裸露
        if (secret == null || secret.isBlank()) {
            throw BusinessException.forbidden("webhook secret 未配置，拒绝处理（请配置 app.gitlab.webhook-secret）");
        }
        // token 缺失 → 拒绝
        if (token == null || token.isBlank()) {
            throw BusinessException.forbidden("Webhook 签名/token 校验失败：缺少 X-Gitlab-Token");
        }
        // 常量时间比较，避免基于比较耗时的时序侧信道
        boolean matched = MessageDigest.isEqual(
                secret.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
        if (!matched) {
            throw BusinessException.forbidden("Webhook 签名/token 校验失败");
        }
    }
}
