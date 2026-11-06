package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.dto.claim.ClaimDetailVO;
import com.bank.aird.entity.Repo;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.service.claim.CodeGenClaimService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * GitLab MR approve 回调入口（对齐 07 §21.5 接口 64、§18.4 路径1 webhook 事件驱动）。
 *
 * <p>复用既有 <b>secret token fail-closed 校验</b>（与 {@code GitLabWebhookController} 同策略，
 * <b>不得放松</b>）：secret 未配置 / token 缺失 / token 不匹配 → 403 拒绝；校验通过后由
 * {@link CodeGenClaimService#onMrApprovalEvent} 触发认领感知（内部再回查 GitLab 确认 approve 与归属）。</p>
 *
 * <p>该端点已在 {@code SecurityConfig} 最小放行（仅 {@code /api/v1/webhooks/gitlab/**}），
 * 访问控制完全依赖本 token 校验；与 {@code app.gitlab.mock} 无关（外部输入，mock 下仍强制校验）。</p>
 */
@RestController
@RequestMapping("/api/v1/webhooks/gitlab")
public class GitLabMrWebhookController extends BaseController {

    private final CodeGenClaimService codeGenClaimService;
    private final RepoRepository repoRepository;
    private final GitLabConfig gitLabConfig;

    public GitLabMrWebhookController(CodeGenClaimService codeGenClaimService,
                                     RepoRepository repoRepository,
                                     GitLabConfig gitLabConfig) {
        this.codeGenClaimService = codeGenClaimService;
        this.repoRepository = repoRepository;
        this.gitLabConfig = gitLabConfig;
    }

    /** 64. GitLab MR approval 回调 → 触发认领感知。 */
    @PostMapping("/mr-approval")
    public ApiResponse<ClaimDetailVO> mrApproval(
            @RequestHeader(value = "X-Gitlab-Token", required = false) String token,
            @RequestBody(required = false) Map<String, Object> payload) {
        verifyToken(token);
        Map<String, Object> body = payload == null ? Map.of() : payload;
        Long repoId = resolveRepoId(body);
        String mrIid = resolveMrIid(body);
        return ApiResponse.ok(codeGenClaimService.onMrApprovalEvent(repoId, mrIid,
                CodeGenClaimService.SRC_WEBHOOK));
    }

    // ---------- 解析 ----------

    private Long resolveRepoId(Map<String, Object> payload) {
        // 兼容显式 repo_id / repoId
        Object explicit = payload.get("repo_id");
        if (explicit == null) {
            explicit = payload.get("repoId");
        }
        if (explicit != null) {
            return asLong(explicit);
        }
        Object project = payload.get("project");
        if (project instanceof Map<?, ?> p) {
            Object id = p.get("id");
            if (id != null) {
                Repo repo = repoRepository.findFirstByProjectId(String.valueOf(id)).orElse(null);
                if (repo != null) {
                    return repo.getId();
                }
                throw BusinessException.notFound("未找到 GitLab project id=" + id + " 对应的仓库");
            }
        }
        throw new BusinessException(400, "webhook payload 缺少 project.id（或 repo_id）");
    }

    private String resolveMrIid(Map<String, Object> payload) {
        Object explicit = payload.get("mr_iid");
        if (explicit == null) {
            explicit = payload.get("mrIid");
        }
        if (explicit != null) {
            return String.valueOf(explicit);
        }
        Object oa = payload.get("object_attributes");
        if (oa instanceof Map<?, ?> m && m.get("iid") != null) {
            return String.valueOf(m.get("iid"));
        }
        throw new BusinessException(400, "webhook payload 缺少 object_attributes.iid（或 mr_iid）");
    }

    private Long asLong(Object v) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            throw new BusinessException(400, "非法 repo_id: " + v);
        }
    }

    /**
     * webhook 签名/token 校验（<b>fail-closed</b>，与 {@code GitLabWebhookController} 同策略）。
     */
    private void verifyToken(String token) {
        String secret = gitLabConfig.getWebhookSecret();
        if (secret == null || secret.isBlank()) {
            throw BusinessException.forbidden("webhook secret 未配置，拒绝处理（请配置 app.gitlab.webhook-secret）");
        }
        if (token == null || token.isBlank()) {
            throw BusinessException.forbidden("Webhook 签名/token 校验失败：缺少 X-Gitlab-Token");
        }
        boolean matched = MessageDigest.isEqual(
                secret.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
        if (!matched) {
            throw BusinessException.forbidden("Webhook 签名/token 校验失败");
        }
    }
}
