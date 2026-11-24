package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.CodeGenConcurrencyConfig;
import com.bank.aird.enums.IdentityPath;
import org.springframework.stereotype.Component;

/**
 * 提交身份路径选择器（三路径，对齐 07 §16.3.2 / §16.7.1）。
 *
 * <p><b>选择逻辑</b>（配置 {@code app.codegen.identity-path}）：{@code AUTO_PATH_A}（默认，有本人凭据）→
 * {@code FORCE_B}（特例授权开启后可用）→ {@code FORCE_C}（无凭据且未获批 → 兜底，本批 fail-closed 阻断）。</p>
 *
 * <p><b>路径可用性（P0 修复口径）</b>：</p>
 * <ul>
 *   <li><b>路径A（默认主推）</b>：牵头人本人凭据 push（OkHttp + 本人 PAT）→ push 账号 = author = committer = 牵头人，
 *       {@code injectedByPlatform=false}，天然合规；</li>
 *   <li><b>路径B（特例授权后可用）</b>：服务账号代提交 —— <b>双门禁</b>：① {@code allow-service-account-impersonation=true}
 *       （默认 false）② 存在<b>特例授权留痕</b>（{@code service-account-authorization-ref}）。满足后以 GitLab
 *       Commits API 实现（{@code author} 注入为牵头人；{@code committer} 由服务账号如实承担），
 *       {@code injectedByPlatform=true}；<b>任一门禁不满足即阻断</b>（60-3 默认禁止）；</li>
 *   <li><b>路径C（半自动）</b>：牵头人本机提交、平台不代 push —— <b>形态1 已上线</b>（平台生成 → 产物落库 →
 *       导出补丁包 → 本机 apply/commit/push → 回来登记分支并回查）。平台这一侧<b>仍不 push</b>（60-3），
 *       所以命中时依旧 fail-closed 阻断，但阻断理由要给出两条出路（绑凭据 / 导出补丁包），
 *       绝不能再说"未实现"，也绝不「声称走 C、实际仍以服务账号代 push」。</li>
 * </ul>
 */
@Component
public class IdentityPathSelector {

    private final CodeGenConcurrencyConfig codeGenConcurrencyConfig;

    public IdentityPathSelector(CodeGenConcurrencyConfig codeGenConcurrencyConfig) {
        this.codeGenConcurrencyConfig = codeGenConcurrencyConfig;
    }

    /** 配置的提交身份路径（缺省 A）。 */
    public IdentityPath configuredPath() {
        IdentityPath p = codeGenConcurrencyConfig.getIdentityPath();
        return p == null ? IdentityPath.AUTO_PATH_A : p;
    }

    /** 是否允许服务账号代提交（60-3，默认 false；唯一权威来源 CodeGenConcurrencyConfig）。 */
    public boolean allowServiceAccountImpersonation() {
        return codeGenConcurrencyConfig.isAllowServiceAccountImpersonation();
    }

    /** 服务账号代提交的<b>特例授权留痕</b>（授权人/时间/范围；默认空 = 未授权）。 */
    public String serviceAccountAuthorizationRef() {
        String ref = codeGenConcurrencyConfig.getServiceAccountAuthorizationRef();
        return ref == null ? "" : ref.trim();
    }

    /** 是否已存在特例授权留痕（非空）。 */
    public boolean hasServiceAccountAuthorization() {
        return !serviceAccountAuthorizationRef().isEmpty();
    }

    /**
     * 选择生效路径。
     *
     * @param hasValidCredential 牵头人是否已绑定有效个人凭据
     */
    public IdentityPath selectPath(boolean hasValidCredential) {
        IdentityPath configured = configuredPath();
        return switch (configured) {
            case FORCE_C -> IdentityPath.FORCE_C;
            case FORCE_B -> IdentityPath.FORCE_B;
            case AUTO_PATH_A -> {
                if (hasValidCredential) {
                    yield IdentityPath.AUTO_PATH_A;
                }
                // 无凭据：特例开关开启 → 候选路径B（仍须通过「授权留痕」门禁）；未开启 → 兜底路径C（fail-closed）
                yield allowServiceAccountImpersonation() ? IdentityPath.FORCE_B : IdentityPath.FORCE_C;
            }
        };
    }

    /**
     * 该路径在平台侧是否已经落地。
     *
     * <p>三条都是 {@code true}：A/B 由平台 push；C 由平台把产物备好（生成 + 落库 + 导出补丁包）、
     * 由人在本机提交（形态1）。<b>"platform 不代 push" 是设计，不是"功能没做"</b>——
     * 两者混为一谈会让人以为这条路走不通，从而放弃 C 去绕路。</p>
     *
     * <p><b>它现在没有生产调用点</b>（只有 {@code IdentityPathSelectorTest} 在用）：这是一句
     * <b>口径断言</b>，不是门禁。真正拦人的是 {@code GitIdentityResolver.resolve()} 的 fail-closed
     * 分支与 {@link #assertImplementable}。别把它读成"有什么东西在这里把关"——
     * 本仓最烦的就是看起来在把关、实际没人调的东西。</p>
     */
    public boolean isImplementable(IdentityPath path) {
        return path != null;
    }

    /**
     * 断言路径可执行；不可执行则抛<b>明确阻断</b>（不静默降级）。
     *
     * <p><b>路径B（服务账号代提交）双门禁（P0 / 60-3）</b>：① 特例开关
     * {@code app.codegen.allow-service-account-impersonation=true}（默认 false）；② 存在<b>特例授权留痕</b>
     * （{@code service-account-authorization-ref}：授权人/时间/范围）。<b>任一不满足即阻断</b>，绝不静默放行。
     * 路径A 为 no-op；路径C 的 fail-closed 阻断在 {@code GitIdentityResolver.resolve()} 里做（因为要给出
     * "绑凭据 / 导出补丁包"两条出路，那里才知道任务上下文）。</p>
     *
     * @param path 目标路径
     */
    public void assertImplementable(IdentityPath path) {
        if (path == IdentityPath.FORCE_B) {
            assertServiceAccountAuthorized();
        }
    }

    /**
     * 路径B 授权门禁：① {@code allow-service-account-impersonation=true}；② 存在特例授权留痕。任一不满足即阻断。
     */
    public void assertServiceAccountAuthorized() {
        if (!allowServiceAccountImpersonation()) {
            throw new BusinessException(409,
                    "路径B（服务账号代提交）需安全团队特例授权："
                            + "app.codegen.allow-service-account-impersonation=true（60-3，默认禁止）。"
                            + "请改用路径A（绑定个人凭据）。");
        }
        if (!hasServiceAccountAuthorization()) {
            throw new BusinessException(409,
                    "路径B（服务账号代提交）缺少特例授权留痕：须配置 "
                            + "app.codegen.service-account-authorization-ref（授权人/授权时间/授权范围），"
                            + "并留审计。未留痕不得以服务账号代 push（60-3）。请改用路径A（绑定个人凭据）。");
        }
    }
}
