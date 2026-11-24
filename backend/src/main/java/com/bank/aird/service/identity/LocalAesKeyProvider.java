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
 * 凭据加密密钥的唯一来源（AES-256，对齐 07 §16.3.6）。
 *
 * <h3>密钥从哪来</h3>
 * <ol>
 *   <li>{@code app.credential.aes-key-ref} —— 环境变量名（如 {@code AES_KEY_REF}），其值为
 *       Base64 或原始 UTF-8 的 16/24/32 字节密钥；<b>生产唯一来源</b>。若该变量取不到值，
 *       也接受配置里直接给出的密钥字面量（便于本地联调）。</li>
 *   <li>{@code app.credential.default-aes-key} —— 写在配置里的密钥，<b>仅 dev/test 生效</b>
 *       （生产用了会被拒绝，见 {@link #failClosed}）。</li>
 * </ol>
 *
 * <h3>没有密钥就拒绝（fail-closed）</h3>
 * <p><b>代码里没有任何内置密钥。</b>两者都没配 → 直接抛异常，消息里写清去配
 * {@code CREDENTIAL_AES_KEY_REF}。绝不允许"找不到密钥就悄悄用一个默认值"：那种做法会让
 * 真实 PAT 被一个写在仓库里的字符串加密，而所有健康检查都显示正常。</p>
 *
 * <p>启动期也会校验一次（{@link #validateOnStartup()}）：配置错了应在启动日志里就红，
 * 而不是等第一个人保存凭据时才发现。</p>
 *
 * <p><b>profile 口径</b>：无激活 profile 时回落到 {@code spring.profiles.default}
 * （{@code application.yml} 默认 {@code dev}）；显式指定非 dev/test/local 的 profile 时视为生产，
 * {@code default-aes-key} 会被拒绝。</p>
 *
 * <p><b>密钥长度</b>：Base64 或原始 UTF-8 的 16/24/32 字节（AES-128/192/256）；
 * 长度不对<b>直接拒绝</b>，不静默补零。</p>
 */
@Component
public class LocalAesKeyProvider {

    private static final Logger log = LoggerFactory.getLogger(LocalAesKeyProvider.class);

    /** 允许使用配置内 {@code default-aes-key} 的 profile（dev/test 语义；local 便于本地联调）。 */
    private static final String[] DEV_TEST_PROFILES = {"dev", "test", "local"};

    private final CredentialConfig credentialConfig;
    private final Environment environment;
    private volatile byte[] cachedKey;

    public LocalAesKeyProvider(CredentialConfig credentialConfig, Environment environment) {
        this.credentialConfig = credentialConfig;
        this.environment = environment;
    }

    /**
     * 启动即校验：密钥非法/缺失 → 启动失败，阻断容器。
     *
     * <p>放在启动期而不是第一次加密时，是因为"加密时才炸"会让系统带着一个必然失败的配置
     * 跑很久，而第一个受害者是保存凭据的开发人员。</p>
     */
    @PostConstruct
    void validateOnStartup() {
        aesKey();
    }

    /**
     * 取 AES 密钥（首次解析后缓存）。
     *
     * @return 16/24/32 字节密钥
     * @throws BusinessException 未配置密钥，或密钥长度非法
     */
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

    /** 解析并校验密钥（来源优先级见类注释）。 */
    private byte[] resolveKey() {
        // ① 环境变量引用（生产唯一来源）
        String ref = credentialConfig.getAesKeyRef();
        String external = null;
        if (ref != null && !ref.isBlank()) {
            external = System.getenv(ref.trim());
            if (external == null || external.isBlank()) {
                // 兼容：ref 直接给出密钥本身（本地联调时省一次 export）
                external = ref.trim();
            }
        }
        if (external != null && !external.isBlank()) {
            byte[] key = decodeAndCheck(external, "环境变量引用(" + ref.trim() + ")");
            log.info("凭据加密密钥已就绪（{} bit，来源=环境变量引用）", key.length * 8);
            return key;
        }

        // ② 配置内的 default-aes-key（仅 dev/test）
        String configuredDefault = credentialConfig.getDefaultAesKey();
        if (configuredDefault != null && !configuredDefault.isBlank()) {
            if (!isDevOrTest()) {
                throw failClosed("app.credential.default-aes-key（配置内的开发密钥）");
            }
            return decodeAndCheck(configuredDefault, "app.credential.default-aes-key");
        }

        // ③ 都没有 → 拒绝（代码里没有兜底密钥）
        throw failClosed("<未配置任何密钥>");
    }

    /** 当前是否处于 dev/test（含 local）profile。 */
    private boolean isDevOrTest() {
        return environment.acceptsProfiles(Profiles.of(DEV_TEST_PROFILES));
    }

    /**
     * 当前生效的 profile（仅用于日志/报错展示）。
     *
     * <p>优先 active；active 为空回落到 default（如 {@code dev}），两者都空才返回 {@code <none>}——
     * 避免日志里出现误导性的 {@code <none>}。</p>
     */
    private String[] activeProfiles() {
        String[] active = environment.getActiveProfiles();
        if (active != null && active.length > 0) {
            return active;
        }
        String[] defaults = environment.getDefaultProfiles();
        return (defaults == null || defaults.length == 0) ? new String[]{"<none>"} : defaults;
    }

    /** fail-closed：没有可用密钥。 */
    private BusinessException failClosed(String source) {
        return new BusinessException(500,
                "凭据加密密钥未配置（当前来源：" + source + "，profile="
                        + String.join("/", activeProfiles()) + "）。"
                        + "请配置 CREDENTIAL_AES_KEY_REF 指向保存密钥的环境变量，并注入该环境变量"
                        + "（值为 Base64 或原始 UTF-8 的 32 字节强随机密钥）。"
                        + "形如：export CREDENTIAL_AES_KEY_REF=AES_KEY_REF && export AES_KEY_REF=<32 字节密钥>。"
                        + "平台拒绝在没有密钥的情况下加密或解密个人凭据（fail-closed），"
                        + "也不会改用任何内置默认密钥。");
    }

    /**
     * 解码并校验密钥：Base64 → 原始 UTF-8 兜底；长度须为 16/24/32 字节，否则直接拒绝（不静默补零）。
     *
     * @param encoded 待解码的密钥
     * @param source  来源描述（进错误信息）
     * @return 密钥字节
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
