package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.CredentialConfig;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * 本地密钥提供者（默认，对齐 07 §16.3.6）。
 *
 * <p><b>密钥来源优先级</b>：① 环境变量引用 {@code app.credential.aes-key-ref}（值为环境变量名，其值为
 * Base64/明文密钥；<b>生产唯一合规来源</b>）；② 配置 {@code app.credential.default-aes-key}
 * （{@code application.yml}，<b>仅 dev/test 生效</b>）；③ 内置开发兜底常量（<b>仅 dev/test 生效</b>，打 WARN）。</p>
 *
 * <p><b>安全约束（fail-closed，P1）</b>：<b>非 dev/test profile</b>（显式声明为 dev/test/local 以外的环境，
 * 如生产/内网）下，若未通过环境变量提供密钥、而需回落到默认占位密钥或内置兜底常量，则<b>启动即失败</b>
 * （{@link #validateOnStartup()}）并抛 {@link BusinessException}，错误信息明确提示需通过
 * {@code AES_KEY_REF} 环境变量注入，<b>绝不用公开已知的弱占位密钥加密真实 PAT</b>。</p>
 *
 * <p><b>profile 判定口径</b>：无激活 profile 时回落到 {@code spring.profiles.default}
 * （{@code application.yml} 中默认 {@code dev}），因此零配置启动即为 dev；若显式指定了
 * 非 dev/test/local 的 profile（如 {@code SPRING_PROFILES_ACTIVE=prod}），则视为生产并 fail-closed。
 * <b>默认 profile 是「默认值」不是「强制值」</b>：显式设置 active 后它完全不再参与判定，安全性不削弱。</p>
 *
 * <p><b>密钥长度（P2-1）</b>：须为 Base64 编码或原始 UTF-8 的 16/24/32 字节（AES-128/192/256）；
 * 长度不足或非法<b>直接拒绝</b>（抛异常），<b>不再静默补零</b>。</p>
 */
@Component
public class LocalAesKeyProvider implements AesKeyProvider {

    private static final Logger log = LoggerFactory.getLogger(LocalAesKeyProvider.class);

    /**
     * 内置开发兜底密钥（仅 dev/test，32 字节 UTF-8，AES-256）。
     * <p><b>非生产密钥</b>：仅供本地开发/测试在未注入密钥时开箱即用；生产环境绝不会使用（fail-closed）。</p>
     */
    static final String DEV_FALLBACK_KEY = "ai-rd-platform-dev-only-key-0000";

    /** 允许使用默认/兜底密钥的 profile（dev/test 语义；local 便于本地联调）。 */
    private static final String[] DEV_TEST_PROFILES = {"dev", "test", "local"};

    private final CredentialConfig credentialConfig;
    private final Environment environment;
    private volatile byte[] cachedKey;

    public LocalAesKeyProvider(CredentialConfig credentialConfig, Environment environment) {
        this.credentialConfig = credentialConfig;
        this.environment = environment;
    }

    /**
     * 启动即校验（fail-closed）：非 dev/test 且未提供外部密钥 → 立即失败，阻断容器启动。
     *
     * <p><b>D4 修复</b>：{@code app.credential.encryption-mode=KMS} 时<b>直接跳过</b>本地密钥校验——
     * 该模式下 {@link KmsAesKeyProvider} 才是实际生效的密钥来源，LOCAL 密钥既不会被使用，
     * 也不应拦住启动。否则「选了 KMS 仍要求注入 {@code AES_KEY_REF}」与 README 描述矛盾。</p>
     */
    @PostConstruct
    void validateOnStartup() {
        if (credentialConfig.isKmsMode()) {
            log.info("凭据加密模式=KMS，跳过 LOCAL 密钥启动校验（密钥由 KmsAesKeyProvider 负责）。");
            return;
        }
        // 触发一次解析：非法/缺失密钥会在启动期直接抛出，避免带病上线
        aesKey();
    }

    @Override
    public byte[] aesKey() {
        byte[] key = cachedKey;
        if (key != null) {
            return key;
        }
        synchronized (this) {
            if (cachedKey == null) {
                cachedKey = resolveKey();
            }
            return cachedKey;
        }
    }

    @Override
    public String mode() {
        return "LOCAL";
    }

    /**
     * 解析并校验本地加密密钥（详见类注释的来源优先级与 fail-closed 约束）。
     */
    private byte[] resolveKey() {
        // ① 环境变量引用（生产唯一合规来源）
        String ref = credentialConfig.getAesKeyRef();
        String external = null;
        if (ref != null && !ref.isBlank()) {
            external = System.getenv(ref.trim());
            if (external == null || external.isBlank()) {
                // 兼容：ref 直接给出密钥本身
                external = ref.trim();
            }
        }
        if (external != null && !external.isBlank()) {
            byte[] key = decodeAndCheck(external, "环境变量引用(" + ref.trim() + ")");
            log.info("凭据加密使用本地密钥（LOCAL，{} bit，来源=环境变量引用）", key.length * 8);
            return key;
        }

        // ②/③ 未提供外部密钥 → 仅 dev/test 允许默认占位/内置兜底
        boolean devOrTest = isDevOrTest();
        String configuredDefault = credentialConfig.getDefaultAesKey();
        if (configuredDefault != null && !configuredDefault.isBlank()) {
            if (!devOrTest) {
                throw failClosed("app.credential.default-aes-key（默认占位密钥）");
            }
            log.warn("凭据加密当前使用 app.credential.default-aes-key（默认占位密钥，{}），"
                    + "仅供 dev/test，切勿用于生产；生产请经环境变量 AES_KEY_REF 注入强随机密钥。",
                    String.join("/", activeProfiles()));
            return decodeAndCheck(configuredDefault, "app.credential.default-aes-key");
        }

        if (!devOrTest) {
            throw failClosed("<未配置任何密钥>");
        }
        log.warn("凭据加密当前使用内置开发兜底密钥（非生产！profile={}）；生产请经环境变量 AES_KEY_REF 注入强随机密钥。",
                String.join("/", activeProfiles()));
        byte[] fallback = DEV_FALLBACK_KEY.getBytes(StandardCharsets.UTF_8);
        if (fallback.length != 32) {
            throw new BusinessException(500, "内置开发兜底密钥长度非法（实际 " + fallback.length + " 字节，应为 32）。");
        }
        return fallback;
    }

    /**
     * 当前是否处于 dev/test（含 local）profile。
     *
     * <p>无激活 profile 时回落到 {@code spring.profiles.default}（{@code application.yml} 默认 {@code dev}）；
     * 若显式指定了非 dev/test/local 的 profile（生产/内网回落到此分支），视为<strong>生产</strong>并 fail-closed。</p>
     */
    private boolean isDevOrTest() {
        return environment.acceptsProfiles(Profiles.of(DEV_TEST_PROFILES));
    }

    /**
     * 当前生效的 profile 列表（仅用于日志/报错展示，不影响安全判定）。
     *
     * <p>优先展示 active profiles；active 为空时回落到 default profiles（如 {@code dev}），
     * 仅当两者都为空才返回 {@code <none>}——避免日志里出现误导性的 {@code <none>}。</p>
     */
    private String[] activeProfiles() {
        String[] active = environment.getActiveProfiles();
        if (active != null && active.length > 0) {
            return active;
        }
        String[] defaults = environment.getDefaultProfiles();
        return (defaults == null || defaults.length == 0) ? new String[]{"<none>"} : defaults;
    }

    /** fail-closed 阻断：生产未提供外部密钥。 */
    private BusinessException failClosed(String source) {
        return new BusinessException(500,
                "生产环境必须通过 AES_KEY_REF 环境变量提供凭据加密密钥（app.credential.aes-key-ref 指向该环境变量）"
                        + "，当前未提供且回落到" + source + "（profile=" + String.join("/", activeProfiles()) + "）。"
                        + "拒绝使用非生产密钥加密真实凭据（fail-closed）。"
                        // 该错误只会在「显式指定了非 dev/test/local profile」时出现（未设置 profile 时默认 dev），
                        // 直接把可执行的三条解法写进报文，避免反复排查
                        + " 修复方式（任选其一）："
                        + " ①【本地/POC，最省事】不要设置 SPRING_PROFILES_ACTIVE —— 未设置时后端按 spring.profiles.default 默认以 dev 运行，零配置即可启动；"
                        + " ②【生产/内网】export CREDENTIAL_AES_KEY_REF=AES_KEY_REF 且 export AES_KEY_REF=<Base64 编码的 32 字节强随机密钥>；"
                        + " ③【需显式 profile 的本地联调】SPRING_PROFILES_ACTIVE=dev（叠加数据库 profile 时用 dev,mysql）。"
                        + " 提示：通过 MAVEN_OPTS 注入 -Dspring.profiles.active 无效——它只作用于 Maven 自身 JVM，不会传递给 spring-boot:run 派生的应用进程。");
    }

    /**
     * 解码并校验密钥：Base64 → 原始 UTF-8 兜底；长度须为 16/24/32 字节，否则<b>直接拒绝</b>（不静默补零）。
     */
    private byte[] decodeAndCheck(String encoded, String source) {
        byte[] key;
        try {
            key = Base64.getDecoder().decode(encoded.trim());
        } catch (IllegalArgumentException e) {
            // 非 Base64：按 UTF-8 原文取字节（便于环境变量注入明文口令）
            key = encoded.trim().getBytes(StandardCharsets.UTF_8);
        }
        if (key.length != 16 && key.length != 24 && key.length != 32) {
            throw new BusinessException(500,
                    "凭据加密密钥长度非法（来源=" + source + "，实际 " + key.length
                            + " 字节）：AES 密钥须为 16/24/32 字节（Base64 编码或原始 UTF-8）。"
                            + "拒绝静默补零归一，请提供合规长度的强随机密钥。");
        }
        return key;
    }
}
