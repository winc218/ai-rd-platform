package com.bank.aird.service.identity;

import com.bank.aird.entity.User;
import com.bank.aird.enums.IdentityCheckResult;
import com.bank.aird.enums.IdentityPath;
import com.bank.aird.enums.LeaderSource;
import com.bank.aird.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 提交身份解析服务（决策A，对齐 07 §16.1 / §16.2 / §16.5）。
 *
 * <p>产出 {@code {author, committer, name, email, domain, source}}；<b>未通过邮箱强校验 → 抛
 * {@link IdentityUnresolvedException} 阻断</b>（核心约束：绝不能放行未校验身份）。</p>
 *
 * <p><b>路径选择</b>（§16.3.2，P0 fail-closed）：默认路径A（牵头人本人凭据 push）；无本人凭据且特例获批 →
 * 路径B（需 JGit，本批未引入 → 阻断）；<b>无本人凭据且未获批 → 路径C —— 因半自动流程未实现，
 * 亦 fail-closed 阻断</b>，绝不「声称走 C、实际仍以服务账号代 push」（60-3）。</p>
 */
@Service
public class GitIdentityResolver {

    private static final Logger log = LoggerFactory.getLogger(GitIdentityResolver.class);

    private final RepoLeaderService repoLeaderService;
    private final UserRepository userRepository;
    private final GitIdentityValidator validator;
    private final IdentityPathSelector pathSelector;
    private final GitCredentialService gitCredentialService;

    public GitIdentityResolver(RepoLeaderService repoLeaderService,
                               UserRepository userRepository,
                               GitIdentityValidator validator,
                               IdentityPathSelector pathSelector,
                               GitCredentialService gitCredentialService) {
        this.repoLeaderService = repoLeaderService;
        this.userRepository = userRepository;
        this.validator = validator;
        this.pathSelector = pathSelector;
        this.gitCredentialService = gitCredentialService;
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
        // 路径A 为 no-op；路径C（半自动未实现）由下方分支 fail-closed 阻断。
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
            // 【P0 核心 · fail-closed】路径C（半自动：牵头人本机提交、平台不代 push）完整流程未实现。
            // 未绑定个人凭据时不得「声称走 C、实际仍用服务账号代 push」——直接阻断并引导绑定。
            throw new IdentityUnresolvedException(IdentityCheckResult.CREDENTIAL_MISSING,
                    "牵头人未绑定 Git 个人凭据，无法以本人身份提交；请先在『我的 Git 凭据』绑定 PAT/OAuth"
                            + "（scope 含 write_repository）。路径C（半自动，牵头人本机提交、平台不代 push）尚未实现，"
                            + "平台默认不以服务账号代 push（60-3），故阻断。");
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
            // 【P0】未绑定凭据（且未获服务账号特例授权 → 路径C，其半自动流程未实现）→ 预览即阻断并引导绑定，
            // 与 resolve() 的 fail-closed 一致（预览不抛异常，仅以提示形式返回）。
            if (path == IdentityPath.FORCE_C) {
                return IdentityPreview.blockedWithLeader(repoId,
                        "牵头人未绑定 Git 个人凭据，无法以本人身份提交；请先在『我的 Git 凭据』绑定 PAT/OAuth",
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
