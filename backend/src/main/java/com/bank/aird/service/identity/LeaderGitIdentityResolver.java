package com.bank.aird.service.identity;

import com.bank.aird.config.GitIdentityConfig;
import com.bank.aird.dto.identity.RepoLeaderVO;
import com.bank.aird.entity.User;
import com.bank.aird.enums.LeaderGitState;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 牵头人 Git 身份「配置能否用于代码生成」的<b>唯一判定处</b>。
 *
 * <p><b>这个类解决的问题</b>：{@code RepoDetail} 曾经写 {@code <GitVerifiedTag ok={true} />}，
 * 触发条件只是「这一行有 leaderId」——{@code RepoLeaderVO} 当时连 gitName/gitEmail 都没有返回，
 * 那个绿色 ✓ 是凭空结论。结论必须有出处，出处就是这里。</p>
 *
 * <p><b>v1.3：域闸受 {@code app.git-identity.enforce-domain} 控制（默认关闭）</b>——
 * 关闭时不会产出 {@link LeaderGitState#DOMAIN_NOT_ALLOWED}（历史「域不合规」的用户因此回到 OK），
 * 但 {@link LeaderGitState#EMAIL_UNVERIFIED} 仍可能出现（历史数据 verified=false）。</p>
 *
 * <p><b>判定顺序（四道闸，与 {@link GitIdentityValidator#check(User)} 逐道对齐）</b>：</p>
 * <ol>
 *   <li>牵头人不存在 → {@link LeaderGitState#NOT_MAINTAINED}</li>
 *   <li>{@code gitName} 或 {@code gitEmail} 为空 → {@link LeaderGitState#NOT_MAINTAINED}</li>
 *   <li>邮箱域命中个人邮箱黑名单（{@link GitIdentityValidator#isBlockedDomain(String)}）
 *       → {@link LeaderGitState#DOMAIN_NOT_ALLOWED}（hint 用黑名单专用文案）</li>
 *   <li>邮箱域不在白名单（{@link GitIdentityValidator#isDomainAllowed(String)}）
 *       → {@link LeaderGitState#DOMAIN_NOT_ALLOWED}</li>
 *   <li>{@code gitEmailVerified != true} → {@link LeaderGitState#EMAIL_UNVERIFIED}</li>
 *   <li>否则 {@link LeaderGitState#OK}</li>
 * </ol>
 *
 * <p><b>第 3 道闸为什么不能省</b>：白名单理论上不会包含 gmail.com，但只要运维把
 * {@code app.git-identity.allowed-domains} 误配成含个人邮箱域，只判白名单的实现就会给出
 * {@code OK}，而真正生成代码时 {@code validateOrThrow} 仍会因黑名单把它挡下来——
 * 界面说「已配置」、系统实际阻断，正是本次改动要根治的那类矛盾。配置写错恰恰是最常见的
 * 运维事故，不能靠「不会发生」规避。</p>
 *
 * <p><b>顺序不能换</b>：先判域再判 verified，才能让「邮箱域写错了却勾了已验证」这类配置
 * 显示成「域不合法」而不是「已验证、没问题」。若只判 verified，这一档会被误报为 OK。</p>
 *
 * <p><b>与 {@code GitIdentityValidator.check(User)} 的差异（照实写明，避免下一个人以为两者可互相替代）</b>：</p>
 * <ul>
 *   <li>四道闸（空字段 / 黑名单 / 白名单 / verified）<b>逐道对齐</b>，通过与否结论一致；
 *       差异在粒度：{@code check(User)} 把所有不通过都压成
 *       {@code IdentityCheckResult.NOT_MAINTAINED}，本类细分成三档，因为界面要给出
 *       不同的下一步动作。</li>
 *   <li>{@code gitAccountRef}（GitLab 用户名/ID）两边都<b>不参与</b>判定——它只用于
 *       approve 归属核对，不是代码生成的阻断条件。</li>
 *   <li>{@code validateOrThrow(User, repoId)} 额外做 GitLab 邮箱注册校验（R3，
 *       {@code GET /users?search=email}）。本类<b>刻意不做</b>：那是网络调用，列表页每行一次
 *       不可接受；而且它回答的是「生成这一刻能不能提交」，不是「配置维护好了没有」。
 *       所以本类的 {@link LeaderGitState#OK} 只代表<b>配置层面</b>可用，
 *       <b>不代表</b> R3 注册校验已通过。</li>
 * </ul>
 *
 * <p>本类只读 {@link User} 与配置，不查库、不发网络请求，因此对列表逐行调用没有额外开销。</p>
 */
@Component
public class LeaderGitIdentityResolver {

    private final GitIdentityValidator validator;
    private final GitIdentityConfig config;

    public LeaderGitIdentityResolver(GitIdentityValidator validator, GitIdentityConfig config) {
        this.validator = validator;
        this.config = config;
    }

    /**
     * 判定单个用户的 Git 身份维护状态。
     *
     * @param user 牵头人（可空：用户已被删除时传 null）
     * @return 事实 + 结论 + 文案（永不为 null；文案永不为空）
     */
    public RepoLeaderVO.LeaderGitIdentity resolve(User user) {
        if (user == null) {
            // 用户不存在时不能借用「去补 Git 身份」那句 hint —— 那会让人白跑一趟。
            LeaderGitState state = LeaderGitState.NOT_MAINTAINED;
            return new RepoLeaderVO.LeaderGitIdentity(false, null, null, false, false, state,
                    state.getLabel(), "牵头人记录指向的用户不存在，无法判定 Git 身份。请重新指定牵头人。");
        }

        String gitName = user.getGitName();
        String gitEmail = user.getGitEmail();
        boolean maintained = !isBlank(gitName) && !isBlank(gitEmail);
        boolean enforceDomain = validator.isDomainCheckEnforced();
        // 事实层照样如实记录（是不是白名单成员），判定层才受开关影响 ——
        // 关掉域校验后，「域不在白名单」仍是真的，只是平台不再据此阻断。
        boolean blockedDomain = maintained && validator.isBlockedDomain(gitEmail);
        boolean domainAllowed = maintained && !blockedDomain && validator.isDomainAllowed(gitEmail);
        boolean emailVerified = Boolean.TRUE.equals(user.getGitEmailVerified());

        LeaderGitState state;
        if (!maintained) {
            state = LeaderGitState.NOT_MAINTAINED;
        } else if (enforceDomain && (blockedDomain || !domainAllowed)) {
            // 只有开关开启时才会出现 DOMAIN_NOT_ALLOWED：关闭后历史「域不合规」的用户
            // 必须能变成 OK，否则界面上会留一个永远修不掉的红/橙标签（修的办法只有改邮箱，
            // 而那时平台并不校验邮箱）。
            // 黑名单与「不在白名单」共用 DOMAIN_NOT_ALLOWED（对用户的可操作下一步相同），
            // 但 hint 分开：黑名单命中更可能是「白名单被误配」，排查方向不同。
            state = LeaderGitState.DOMAIN_NOT_ALLOWED;
        } else if (!emailVerified) {
            state = LeaderGitState.EMAIL_UNVERIFIED;
        } else {
            state = LeaderGitState.OK;
        }

        // OK 的默认文案是「邮箱域在白名单内且已验证」——域校验关闭时这句是**假话**：
        // 平台这次根本没看域。用一个通过的标记去覆盖一件没查过的事，是本项目反复踩过的坑
        // （见 26 号文「未采集≠通过」的同一类口径）。所以关闭阀门时换掉这句，
        // 而不是留着它让人以为域已经核过。
        String hint = state.hint(allowedDomainsText(), blockedDomain);
        if (state == LeaderGitState.OK && !enforceDomain) {
            hint = "邮箱已填写并已验证。域校验已关闭（app.git-identity.enforce-domain=false），"
                    + "本次未校验邮箱域 —— 平台只校验配置，不验证提交人身份。";
        }

        return new RepoLeaderVO.LeaderGitIdentity(maintained, gitName, gitEmail, emailVerified,
                domainAllowed, state, state.getLabel(), hint);
    }

    /** 当前白名单（逗号分隔，用于 hint 文案；与 {@link GitIdentityValidator} 同一份配置）。 */
    public String allowedDomainsText() {
        List<String> allowed = config.allowedDomainList();
        return allowed.isEmpty() ? "未配置" : String.join(",", allowed);
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
