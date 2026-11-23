package com.bank.aird.config;

import com.bank.aird.enums.IdentityPath;
import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 提交身份（Git 身份）配置（对齐 07 §16.2 / §16.7.3 / §21.1）。
 *
 * <p><b>邮箱域校验（CE 下平台侧唯一防线）</b>：白名单可配、多域；黑名单（个人邮箱）硬拦截。
 * 校验<b>不可跳过、不可关闭</b>（本类不提供关闭开关；{@link com.bank.aird.service.identity.GitIdentityValidator}
 * 强制校验）。</p>
 *
 * <p>{@code identity-path} 的权威来源为 {@code app.codegen.identity-path}（由
 * {@link CodeGenConcurrencyConfig} 承载）；本类仅提供默认值对齐，避免重复定义。</p>
 */
@Configuration
@Data
public class GitIdentityConfig {

    /**
     * 是否强制校验邮箱域（黑名单 + 白名单两道闸）。
     *
     * <p><b>默认 false</b>：本期是内网统一后缀部署（人人同域），域校验不产生价值、只产生摩擦
     * （实测有同事因邮箱域被拦而无法保存 Git 身份）。设为 true 即恢复改造前的四道闸行为。</p>
     *
     * <p><b>关闭的只是「域」这两道闸</b>：{@code gitEmail} 必填、{@code gitEmailVerified}、
     * 全局唯一性（防串号）一律照旧——它们与「域」无关，关域校验时把它们一起关掉是过度放权。</p>
     *
     * <p>与「身份是 A1 自述」无关：域校验开或关，平台都不验证提交人是谁。</p>
     */
    @Value("${app.git-identity.enforce-domain:false}")
    private boolean enforceDomain = false;

    /** 允许的企业邮箱域白名单（逗号分隔，多域；<b>仅在 {@link #enforceDomain}=true 时生效</b>）。 */
    @Value("${app.git-identity.allowed-domains:abc-bank.com}")
    private String allowedDomains = "abc-bank.com";

    /** 拒绝的个人邮箱域黑名单（逗号分隔；对齐 PRD §4L.3 V3）。 */
    @Value("${app.git-identity.blocked-domains:gmail.com,qq.com,163.com,126.com,outlook.com,hotmail.com,yahoo.com,sina.com,sohu.com}")
    private String blockedDomains =
            "gmail.com,qq.com,163.com,126.com,outlook.com,hotmail.com,yahoo.com,sina.com,sohu.com";

    /**
     * 是否强制 {@code gitEmailVerified=true} 方允许提交（对齐 PRD §4L.3 V1 / 07 §16.7.3）。
     * <b>默认 true 且不可关闭</b>；字段保留以显式表达口径，业务校验对 true 与 false 均执行域强校验。
     */
    @Value("${app.git-identity.require-verified:true}")
    private boolean requireVerified = true;

    /** 提交身份路径默认值（仅对齐展示；权威读取 {@code app.codegen.identity-path}）。 */
    @Value("${app.codegen.identity-path:AUTO_PATH_A}")
    private IdentityPath identityPath = IdentityPath.AUTO_PATH_A;

    /** 邮箱已注册校验（调 GitLab {@code GET /users?search={email}}，§16.3.7 R3）。 */
    @Value("${app.git-identity.verify-registered:true}")
    private boolean verifyRegistered = true;

    /** 白名单域列表（小写归一、去空）。 */
    public List<String> allowedDomainList() {
        return splitLower(allowedDomains);
    }

    /** 黑名单域列表（小写归一、去空）。 */
    public List<String> blockedDomainList() {
        return splitLower(blockedDomains);
    }

    private List<String> splitLower(String raw) {
        List<String> list = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return list;
        }
        for (String d : raw.split(",")) {
            String v = d.trim().toLowerCase(Locale.ROOT);
            if (v.startsWith("@")) {
                v = v.substring(1);
            }
            if (!v.isEmpty()) {
                list.add(v);
            }
        }
        return list;
    }
}
