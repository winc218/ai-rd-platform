package com.bank.aird.service.identity;

import com.bank.aird.entity.User;
import com.bank.aird.enums.IdentityCheckResult;
import com.bank.aird.enums.IdentityPath;
import com.bank.aird.enums.LeaderSource;
import com.bank.aird.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 提交身份解析服务（决策A，对齐 07 §16.1 / §16.2 / §16.5）。
 *
 * <p>产出 {@code {author, committer, name, email, domain, source}}；<b>未通过邮箱强校验 → 抛
 * {@link IdentityUnresolvedException} 阻断</b>（核心约束：绝不能放行未校验身份）。</p>
 *
 * <p><b>路径选择</b>（§16.3.2，P0 fail-closed）：默认路径A（牵头人本人凭据 push）；无本人凭据且特例获批 →
 * 路径B（服务账号代提交，需双门禁）；<b>无本人凭据且未获批 → 路径C（半自动）</b>——<b>形态1 已上线</b>：
 * 平台生成 + 产物落库 + 导出补丁包，牵头人在本机 apply/commit/push 后回来登记分支并回查。
 * 平台上仍<b>不代 push</b>（60-3），所以 resolve() 依旧 fail-closed 阻断，但阻断文案必须同时给出
 * 「绑凭据」和「导出补丁包」两条出路——只说前者会把人赶去绕远路。</p>
 */
@Service
public class GitIdentityResolver {

    private static final Logger log = LoggerFactory.getLogger(GitIdentityResolver.class);

    private final RepoLeaderService repoLeaderService;
    private final UserRepository userRepository;
    private final GitIdentityValidator validator;
    private final IdentityPathSelector pathSelector;
    private final GitCredentialService gitCredentialService;
    private final com.bank.aird.service.RbacService rbacService;

    /**
     * 「导出补丁包」入口（前端按钮 + 后端端点）共同要求的权限点。
     *
     * <p>前端 {@code PatchBundleDownloadCard} 判 {@code codegen:run} 或 {@code codegen:verify-branch}，
     * 后端 {@code CodeGenController} 的补丁包端点也是这两个之一。两边口径必须一致：只要这里判「有」，
     * 阻断文案才允许说「直接点本任务的导出补丁包」。</p>
     */
    private static final List<String> PATCH_BUNDLE_PERMISSIONS =
            List.of("codegen:run", "codegen:verify-branch");

    public GitIdentityResolver(RepoLeaderService repoLeaderService,
                               UserRepository userRepository,
                               GitIdentityValidator validator,
                               IdentityPathSelector pathSelector,
                               GitCredentialService gitCredentialService,
                               com.bank.aird.service.RbacService rbacService) {
        this.repoLeaderService = repoLeaderService;
        this.userRepository = userRepository;
        this.validator = validator;
        this.pathSelector = pathSelector;
        this.gitCredentialService = gitCredentialService;
        this.rbacService = rbacService;
    }

    /**
     * 解析指定仓库的提交身份（3 级取牵头人 → 邮箱强校验 → 选路径 → 取本人凭据）。
     *
     * @param repoId        仓库
     * @param requirementId 需求（可空）
     * @return 提交身份（author=committer=牵头人；路径A 携带本人凭据）
     * @throws IdentityUnresolvedException 牵头人缺失 / 身份未维护 / 域校验未通过 / 凭据缺失
     */
    public ResolvedIdentity resolve(Long repoId, Long requirementId) {
        RepoLeaderService.LeaderResolution leader = repoLeaderService.resolve(repoId, requirementId);
        User user = userRepository.findById(leader.leaderId())
                .orElseThrow(() -> new IdentityUnresolvedException(IdentityCheckResult.NOT_MAINTAINED,
                        "牵头人不存在: " + leader.leaderId()));

        // 核心约束：邮箱域强校验 + gitEmailVerified，未通过即阻断（不可跳过）
        validator.validateOrThrow(user, repoId);

        String authorName = user.getGitName();
        String authorEmail = validator.normalize(user.getGitEmail());
        String domain = validator.domainOf(authorEmail);

        boolean hasCredential = gitCredentialService.hasValidCredential(user.getId(), repoId);
        IdentityPath path = pathSelector.selectPath(hasCredential);

        // fail-closed：路径B（服务账号代提交）须通过「特例开关 + 授权留痕」双门禁，未满足即阻断（P0 / 60-3）；
        // 路径A 为 no-op；路径C（半自动，形态1 已上线）由下方分支 fail-closed 阻断——
        // 平台仍不代 push（60-3），阻断文案给出「绑凭据 / 导出补丁包」两条出路。
        pathSelector.assertImplementable(path);

        PushCredential pushCredential = null;
        boolean injectedByPlatform = false;
        if (path == IdentityPath.AUTO_PATH_A) {
            pushCredential = gitCredentialService.decryptForUse(user.getId(), repoId);
            if (pushCredential == null) {
                // 路径A 无有效凭据 → 阻断并引导绑定（绝不静默回落为「服务账号代 push」）
                throw new IdentityUnresolvedException(IdentityCheckResult.CREDENTIAL_MISSING,
                        "牵头人未绑定 Git 个人凭据，无法以本人身份提交；请先在『我的 Git 凭据』绑定 PAT/OAuth"
                                + "（scope 含 write_repository）");
            }
        } else if (path == IdentityPath.FORCE_B) {
            // 服务账号代提交（已通过特例授权双门禁）：author 注入为牵头人；push 用服务账号，committer 由服务账号
            // 如实承担（平台注入与 push 账号不同的 author → injectedByPlatform=true）。
            injectedByPlatform = true;
        } else {
            // 【P0 核心 · fail-closed】路径C（半自动：牵头人本机提交、平台不代 push）。
            // 形态1 上线后**这条路是通的**：平台生成 → 产物落库 → 导出补丁包 → 人在本机 apply/commit/push
            // → 回来登记分支并回查。所以绝不能说"尚未实现"——那会把人往"只能去绑 PAT"这一条路上赶，
            // 而他此刻其实就能把活干完。仍然不变的是：绝不以服务账号代 push（60-3）。
            throw new IdentityUnresolvedException(IdentityCheckResult.CREDENTIAL_MISSING,
                    patchOrCredentialGuidance(leader.leaderId()));
        }

        ResolvedIdentity resolved = new ResolvedIdentity(user.getId(), leader.source(), user.getName(),
                authorName, authorEmail, authorName, authorEmail, domain, path, injectedByPlatform,
                pushCredential);
        log.debug("解析提交身份：repoId={} leaderId={} source={} path={} injected={}",
                repoId, user.getId(), leader.source(), path, injectedByPlatform);
        return resolved;
    }

    /**
     * 提交身份<b>预览</b>（对齐 07 §16.2 R7 / §21.2 接口 52）——<b>不抛异常</b>，阻断以提示形式返回。
     */
    public IdentityPreview preview(Long repoId, Long requirementId) {
        try {
            RepoLeaderService.LeaderResolution leader = repoLeaderService.resolve(repoId, requirementId);
            User user = userRepository.findById(leader.leaderId()).orElse(null);
            if (user == null) {
                return IdentityPreview.blocked(repoId, "牵头人不存在: " + leader.leaderId(),
                        IdentityCheckResult.NOT_MAINTAINED);
            }
            GitIdentityValidator.ValidationResult vr = validator.check(user);
            boolean hasCredential = gitCredentialService.hasValidCredential(user.getId(), repoId);
            String email = validator.normalize(user.getGitEmail());
            String domain = validator.domainOf(email);
            if (!vr.ok()) {
                return IdentityPreview.blockedWithLeader(repoId, vr.reason(), vr.checkResult(),
                        leader, user, null, domain, hasCredential);
            }
            if (!validator.isEmailRegistered(user.getGitEmail(), repoId)) {
                return IdentityPreview.blockedWithLeader(repoId,
                        "邮箱未注册为 GitLab 用户（R3）：" + email, IdentityCheckResult.NOT_MAINTAINED,
                        leader, user, email, domain, hasCredential);
            }
            IdentityPath path = pathSelector.selectPath(hasCredential);
            // 【P0】未绑定凭据（且未获服务账号特例授权 → 路径C）→ 预览即阻断，但**必须同时给出出路**：
            // 绑凭据（路径A），以及——只有当牵头人真有权限、页面上真有那个按钮时——导出补丁包本机提交
            // （路径C 形态1）。说「两条路」却只显示一条，比只说一条更坏。
            if (path == IdentityPath.FORCE_C) {
                return IdentityPreview.blockedWithLeader(repoId,
                        patchOrCredentialGuidance(leader.leaderId()),
                        IdentityCheckResult.CREDENTIAL_MISSING, leader, user, email, domain, hasCredential);
            }
            String name = user.getGitName();
            return new IdentityPreview(repoId, false, null, IdentityCheckResult.OK, leader.leaderId(),
                    leader.source(), user.getName(), name, email, name, email, domain, path,
                    path.getLabel(), hasCredential, path == IdentityPath.FORCE_B);
        } catch (IdentityUnresolvedException e) {
            return IdentityPreview.blocked(repoId, e.getMessage(), e.getCheckResult());
        }
    }

    /**
     * 路径C 阻断文案（{@code resolve()} 抛异常 与 {@code preview()} 回包<b>唯一来源</b>）。
     *
     * <p><b>为什么必须按权限分流</b>：这句文案原来无条件写「有两条路：① 绑凭据 ② 直接点本任务的
     * 「导出补丁包」」。但 ② 的按钮在 {@code PatchBundleDownloadCard} 里是
     * {@code usePermission('codegen:run') || usePermission('codegen:verify-branch')}，后端端点同样只授这两个；
     * QA 与业务负责人<b>两个都没有</b>。而牵头人是不按角色过滤的——任意 {@code userId} 都能当牵头人。
     * 于是对 QA/业务牵头的需求，这句话承诺了一个页面上根本不存在的按钮（v1.3 验收表判定的唯一一条「假话」）。</p>
     *
     * <p><b>甲案</b>（{@code docs/product/v1.3-路径C文案验收表-2026-11-25.md:70}）：有权限说两条路；
     * 没权限只说 ①，并写清「补丁包需联系有权限的同事导出」——既不撒谎，也不让人以为这条路彻底不存在。</p>
     *
     * <p><b>同源要求</b>：口径只在这里判一次，resolve/preview 都调它。原来那句话是同一句抄了两遍，
     * 改一处漏一处是注定的；再抄第三遍就是把同一个坑挖深。</p>
     *
     * @param leaderId 牵头人（可空：空则按「无权限」处理，fail-closed 到保守文案）
     */
    private String patchOrCredentialGuidance(Long leaderId) {
        String head = "牵头人未绑定 Git 个人凭据，平台不会以服务账号代 push（60-3）。";
        String bindPath = "① 在『我的 Git 凭据』绑定 PAT/OAuth（scope 含 write_repository），平台直接代提交；";
        if (!canExportPatchBundle(leaderId)) {
            return head + "有一条路：" + bindPath
                    + "（「导出补丁包」需联系有 codegen 权限的同事导出，再在本机 apply 后自行 commit/push。）";
        }
        return head + "有两条路：" + bindPath
                + "② 直接点本任务的「导出补丁包」，在本机 apply 后自行 commit/push，"
                + "再回来登记分支并回查。";
    }

    /**
     * 牵头人是否有「导出补丁包」入口的权限（与前端按钮、后端端点同一判据）。
     *
     * <p>拿不到用户 / 权限聚合异常时返回 {@code false}：宁可少说一条路，也不承诺一个点不到的按钮。</p>
     */
    private boolean canExportPatchBundle(Long leaderId) {
        if (leaderId == null) {
            return false;
        }
        try {
            for (String permission : PATCH_BUNDLE_PERMISSIONS) {
                if (rbacService.hasPermission(leaderId, permission)) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException ex) {
            log.warn("判定牵头人补丁包权限失败，按无权限处理（文案只说绑凭据）：leaderId={}", leaderId, ex);
            return false;
        }
    }

    /**
     * 提交身份预览结果（含阻断提示；不抛异常）。
     */
    public record IdentityPreview(
            Long repoId,
            boolean blocked,
            String blockReason,
            IdentityCheckResult checkResult,
            Long leaderId,
            LeaderSource leaderSource,
            String leaderName,
            String authorName,
            String authorEmail,
            String committerName,
            String committerEmail,
            String domain,
            IdentityPath path,
            String pathLabel,
            boolean credentialBound,
            boolean injectedByPlatform) {

        static IdentityPreview blocked(Long repoId, String reason, IdentityCheckResult result) {
            return new IdentityPreview(repoId, true, reason, result, null, null, null,
                    null, null, null, null, null, null, null, false, false);
        }

        static IdentityPreview blockedWithLeader(Long repoId, String reason, IdentityCheckResult result,
                                                 RepoLeaderService.LeaderResolution leader, User user,
                                                 String email, String domain, boolean credentialBound) {
            String name = user.getGitName();
            return new IdentityPreview(repoId, true, reason, result, leader.leaderId(), leader.source(),
                    user.getName(), name, email, name, email, domain, null, null, credentialBound, false);
        }
    }
}
