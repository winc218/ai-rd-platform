package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.entity.Repo;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.service.MrReviewNoteService;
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
 * GitLab webhook 回调入口（对齐 07 §21.5 接口 64、§18.4 路径1 webhook 事件驱动）。
 *
 * <p>复用既有 <b>secret token fail-closed 校验</b>（与 {@code GitLabWebhookController} 同策略，
 * <b>不得放松</b>）：secret 未配置 / token 缺失 / token 不匹配 → 403 拒绝；校验通过后按
 * {@code object_kind} 分流：</p>
 * <ul>
 *   <li>{@code note} → {@link MrReviewNoteService#ingestFromWebhook}（P0-3：MR 评审意见回流）；</li>
 *   <li>其余 → {@link CodeGenClaimService#onMrApprovalEvent}（认领感知，行为与本改造前逐字一致）。</li>
 * </ul>
 *
 * <p><b>为什么复用同一个端点、不新开一个</b>：GitLab 一个 project webhook 只有一个 URL 字段。
 * 新开端点 = 要求客户改配置 = 漏改即不上线；而 note 事件本来就会打到这个 URL（PRD P0-2）。
 * 因此端点名 {@code /mr-approval} 保持不变，只在方法内分流。</p>
 *
 * <p>该端点已在 {@code SecurityConfig} 最小放行（仅 {@code /api/v1/webhooks/gitlab/**}），
 * 访问控制完全依赖本 token 校验；与 {@code app.gitlab.mock} 无关（外部输入，mock 下仍强制校验）。</p>
 */
@RestController
@RequestMapping("/api/v1/webhooks/gitlab")
public class GitLabMrWebhookController extends BaseController {

    private final CodeGenClaimService codeGenClaimService;
    private final MrReviewNoteService mrReviewNoteService;
    private final RepoRepository repoRepository;
    private final GitLabConfig gitLabConfig;

    public GitLabMrWebhookController(CodeGenClaimService codeGenClaimService,
                                     MrReviewNoteService mrReviewNoteService,
                                     RepoRepository repoRepository,
                                     GitLabConfig gitLabConfig) {
        this.codeGenClaimService = codeGenClaimService;
        this.mrReviewNoteService = mrReviewNoteService;
        this.repoRepository = repoRepository;
        this.gitLabConfig = gitLabConfig;
    }

    /**
     * 64. GitLab 回调：note 事件 → 评审意见落库；其余 → 触发认领感知。
     *
     * <p>返回类型从 {@code ApiResponse<ClaimDetailVO>} 改为 {@code ApiResponse<Object>}：
     * 两条分支的 data 形状不同（{@code IngestResult} / {@code ClaimDetailVO}），
     * 用 Object 如实表达"这个端点有两种回执"。这是本次唯一需要触碰既有测试声明的地方。</p>
     */
    @PostMapping("/mr-approval")
    public ApiResponse<Object> mrApproval(
            @RequestHeader(value = "X-Gitlab-Token", required = false) String token,
            @RequestBody(required = false) Map<String, Object> payload) {
        verifyToken(token);
        Map<String, Object> body = payload == null ? Map.of() : payload;
        if ("note".equals(str(body.get("object_kind")))) {
            // note 分支自己解析 project / MR iid，且<b>永不抛业务异常</b>：
            // 一切"与我无关"的情况都是 200 + WARN + 不落库（AC4/AC6）。理由见 MrReviewNoteService 类注释。
            return ApiResponse.ok(mrReviewNoteService.ingestFromWebhook(body));
        }
        Long repoId = resolveRepoId(body);
        String mrIid = resolveMrIid(body);
        return ApiResponse.ok(codeGenClaimService.onMrApprovalEvent(repoId, mrIid,
                CodeGenClaimService.SRC_WEBHOOK));
    }

    // ---------- 解析 ----------

    /**
     * 解析仓库 id（<b>仅用于 approval 分支</b>）。
     *
     * <p>未映射的 project 在这里抛 404 —— 这对 approval 是正确语义（有人 @ 了平台但仓库没登记，
     * 要让人看见错误），但对 <b>note</b> 分支违反 AC6（要求 200 + WARN）。所以 note 分支
     * 不复用本方法，自己解析（见 {@code MrReviewNoteService#ingestFromWebhook}）。</p>
     */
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

    /**
     * 解析 MR iid（<b>只能用于 approval 分支</b>）。
     *
     * <p>⚠️ <b>绝不能用于 note 事件</b>：本方法读的是 {@code object_attributes.iid}，
     * 而在 note 事件里那是<b>这条 note 自己的 iid</b>，不是 MR 的 iid。复用会把评审意见
     * <b>静默挂到错误的 MR 上</b>——不报错、不告警。note 分支的取值顺序是
     * {@code merge_request.iid} → {@code object_attributes.noteable_iid} → 都缺则 MALFORMED。</p>
     */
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

    /** 任意值 → 非空字符串；null/空串一律 null（用于 {@code object_kind} 这类判断，不需要区分）。 */
    private static String str(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? null : text;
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
