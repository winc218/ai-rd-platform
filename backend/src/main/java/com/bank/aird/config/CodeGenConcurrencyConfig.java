package com.bank.aird.config;

import com.bank.aird.enums.IdentityPath;
import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * 代码生成并发/隔离/提交身份配置（对齐 07 §7 / §8 / §16.3）。
 *
 * <p>#34=C 多仓库提交策略可配（默认严格 A）；#59=A 严格全仓库认领后放行；
 * v10.0 提交身份默认路径A（{@code AUTO_PATH_A}）。</p>
 */
@Configuration
@Data
public class CodeGenConcurrencyConfig {

    /** 最大并发代码生成数（#42：min(CPU/2, 4)）。 */
    @Value("${app.codegen.max-concurrency:4}")
    private int maxConcurrency = 4;

    /** 有界排队容量（超限排队等待）。 */
    @Value("${app.codegen.queue-capacity:100}")
    private int queueCapacity = 100;

    /** 需求级分布式锁 TTL（秒）。 */
    @Value("${app.codegen.lock-ttl-seconds:1800}")
    private int lockTtlSeconds = 1800;

    /** 提交身份路径（v10.0 默认路径A）。 */
    @Value("${app.codegen.identity-path:AUTO_PATH_A}")
    private IdentityPath identityPath = IdentityPath.AUTO_PATH_A;

    /** 是否允许服务账号代提交（60-3 默认 false，须安全特例授权留痕）。 */
    @Value("${app.codegen.allow-service-account-impersonation:false}")
    private boolean allowServiceAccountImpersonation = false;

    /**
     * 服务账号代提交的<b>特例授权留痕</b>（60-3 / P0）——授权人 / 授权时间 / 授权范围。
     *
     * <p>仅当 {@link #allowServiceAccountImpersonation} 为 {@code true} <b>且</b>本字段非空时，路径B 才算
     * 「已获特例授权」；否则 {@link com.bank.aird.service.identity.IdentityPathSelector#assertImplementable}
     * 明确阻断。默认空串（未授权）。</p>
     */
    @Value("${app.codegen.service-account-authorization-ref:}")
    private String serviceAccountAuthorizationRef = "";

    /** 多仓库放行门槛：全仓库认领后放行（#59=A 默认 true）。 */
    @Value("${app.codegen.claim-require-all-repos:true}")
    private boolean claimRequireAllRepos = true;

    /** 多仓库提交策略：STRICT（默认严格 A）/ INDEPENDENT（独立 B）（#34=C）。 */
    @Value("${app.codegen.multi-repo-strategy:${app.codegen.multi-repo-submit-strategy:STRICT}}")
    private String multiRepoSubmitStrategy = "STRICT";
}
