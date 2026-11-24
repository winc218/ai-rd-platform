package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.Repo;
import com.bank.aird.service.identity.RepoReadTokenResolver;
import org.springframework.stereotype.Component;

/**
 * 读仓库内容之前的<b>凭据门禁</b>。
 *
 * <h3>它挡的是什么</h3>
 * <p>{@link RepoReadTokenResolver} 在一把钥匙都取不到时给的是<b>空 token + {@code Source.NONE}</b>。
 * 调用方若照发不误，打出去的是<b>匿名请求</b>——私有仓库一律 404；而 404 在下游被解释成
 * "分支上没有这个文件"，于是界面写出「N 个文件缺失（没推上来）」。</p>
 *
 * <p>这就是本项目反复在修的那类缺陷：<b>把"我没有读权限"写成"你没做"</b>。人看到"你没推上来"
 * 会去重推一遍，推完还是一样——因为问题根本不在他那边。</p>
 *
 * <h3>所以口径定在这里</h3>
 * <p>入口先要凭据；取不到就 <b>502「查不了」</b>，不往下走、不判任何文件。这样下游那条
 * {@code null}（404）就<b>只可能</b>表示"有凭据、但这个 ref 上确实没有这个文件"，两义变一义。</p>
 *
 * <p><b>不重复实现三层解析</b>：直接复用 {@link RepoReadTokenResolver#requireToken}
 * （仓库绑定 → 个人凭据 → 全局 Token），只把它的 400 换成本层的 502 语义——
 * 400 在那个上下文里是"你该去配凭据"，而在这里它的含义是"这次判定做不了"，两者不能混。</p>
 */
@Component
public class RepoReadAccess {

    private final RepoReadTokenResolver resolver;

    public RepoReadAccess(RepoReadTokenResolver resolver) {
        this.resolver = resolver;
    }

    /**
     * 断言这次读操作有可用凭据。
     *
     * @param repo        目标仓库（可空：空即无法读取）
     * @param actorUserId 操作人（可空：空则只有仓库绑定 / 全局 Token）
     * @param purpose     这次读是用来干什么的（写进提示，让人知道"哪一步"查不了）
     * @throws BusinessException 502：一把钥匙都没有
     */
    public void assertReadable(Repo repo, Long actorUserId, String purpose) {
        requireToken(repo, actorUserId, purpose);
    }

    /**
     * 同上，但把 token 交回来。
     *
     * <p><b>为什么需要拿在手上</b>：同一个流程里后续还要用<b>同一个凭据</b>去读基线 commit /
     * 被验提交。若这里只做"检查"、后面交给 {@code resolveToken(repo)} 重新解析，
     * 就会出现"检查用操作人的钥匙、读取用服务账号的钥匙"——私有库上表现为"检查过了却读不到"。</p>
     *
     * @return 非空 token
     */
    public String requireToken(Repo repo, Long actorUserId, String purpose) {
        if (repo == null) {
            throw new BusinessException(502, "没有指定仓库，无法读取内容（" + purpose + "）。");
        }
        try {
            return resolver.requireToken(repo, actorUserId, purpose);
        } catch (BusinessException e) {
            throw new BusinessException(502,
                    "读不到仓库「" + repo.getName() + "」的内容（" + purpose + "）：没有可用凭据。"
                            + "这是「平台查不了」，不代表提交或生成产物有问题——本次无法判定。"
                            + "绑定个人凭据（或为该仓库配置系统凭据）后重试即可。");
        }
    }
}
