package com.bank.aird.service.parse;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.AiParseConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 阶段键与配置键的对账：{@code stageKey(x)} 的返回值必须真的存在于
 * {@code application.yml} 的 {@code app.ai.parse.max-retries} 键集合里。
 *
 * <p><b>为什么这条判据值得单独写</b>：{@code stageKey} 的 {@code switch} 缺一个
 * {@code case} 不会报错、不会抛异常、也不会让任何一条现有测试变红——它会安静地落到
 * {@code default -> stage.toLowerCase(Locale.ROOT)}，得到一个「看起来很像对」的键，
 * 然后在 {@code AiParseConfig#maxRetriesFor} 里 {@code getProperty} 拿到 null，
 * 回退到 {@code defaultMaxRetries = 3}。<b>结果是对的（3），理由是错的</b>，
 * 而 {@code spec_review} 与 {@code spec-review} 这种差别，只有把两边的集合摆在一起才看得见。</p>
 *
 * <p><b>为什么用反射枚举 {@code STAGE_*} 而不是把九个常量抄进测试</b>：抄进去的那份清单，
 * 会在「有人新增一个 {@code STAGE_X} 却忘了加 yml 键」时依然全绿——因为它压根没被点到。
 * 反射枚举让「新增常量」本身就进入判据的覆盖面。</p>
 *
 * <p><b>为什么读 yml 文件而不是读 {@code Environment}</b>：这里要验的是
 * 「配置里写了没有」这个事实。{@code Environment} 会把未定义的键答成 null，
 * 但也会把 {@code application-test.yml} 里的覆盖算进来——两者都不是本判据要问的问题。
 * 用 Spring 自己的 {@link YamlPropertySourceLoader} 读原文件，拿到的是扁平的
 * {@code app.ai.parse.max-retries.<key>} 全量键，与运行期生效的那套键同名同形。</p>
 */
class AiParseStageKeyConfigTest {

    private static final String RETRIES_PREFIX = "app.ai.parse.max-retries.";

    private AiStructuredOutputService service() {
        AiParseConfig cfg = new AiParseConfig(new MockEnvironment());
        return new AiStructuredOutputService(
                new ResilientJsonParser(cfg),
                new ParseQualityRecorder(null, cfg, new IdGenerator()),
                new AiPromptEnhancer(),
                cfg);
    }

    @Test
    void everyStageKeyMustExistInApplicationYml() throws IOException {
        Set<String> ymlKeys = maxRetriesKeysFromYml();
        AiStructuredOutputService svc = service();

        List<String> problems = new ArrayList<>();
        for (Field f : aiStructuredOutputServiceStageFields()) {
            String stage;
            try {
                stage = (String) f.get(null);
            } catch (IllegalAccessException e) {
                throw new AssertionError("读不了常量 " + f.getName(), e);
            }
            String key = svc.stageKey(stage);
            if (!ymlKeys.contains(key)) {
                problems.add(f.getName() + " = \"" + stage + "\" → stageKey 返回 \"" + key
                        + "\"，但 application.yml 的 max-retries 下没有这个键（现有键："
                        + new TreeSet<>(ymlKeys) + "）");
            }
        }

        assertTrue(problems.isEmpty(),
                "stageKey 与 application.yml 的 max-retries 键对不上，这些阶段会静默回退到 default=3"
                        + "（结果对、理由错）：\n  " + String.join("\n  ", problems));
    }

    @Test
    void specReviewMapsToHyphenatedKeyAndIsConfigured() {
        AiStructuredOutputService svc = service();
        // ③ 预评审走解析链（结果是 STRUCTURED 解析出来的），它不是「跳过解析链」的阶段。
        assertEquals("spec-review", svc.stageKey(AiStructuredOutputService.STAGE_SPEC_REVIEW),
                "③ 预评审的 max-retries 键必须是 spec-review；写成 spec_review 会静默取默认值");
        assertTrue(maxRetriesKeysFromYml().contains("spec-review"),
                "application.yml 的 max-retries 下必须有 spec-review 键");
    }

    @Test
    void reverseControlDetectsAKeyThatIsNotConfigured() {
        // 正向控制：判据本身必须能红。造一个不存在的阶段名，stageKey 会走 default 分支
        // 得到小写形式，若这个键恰好不在 yml 里，判据就必须抓到它——否则上面两条
        // 只是「恰好一起变绿」的巧合。
        AiStructuredOutputService svc = service();
        String key = svc.stageKey("NOT_A_REAL_STAGE");
        assertEquals("not_a_real_stage", key);
        assertTrue(!maxRetriesKeysFromYml().contains(key),
                "样本键不应存在于 yml，否则这条正向控制失去意义");
    }

    /** {@code AiStructuredOutputService} 里所有 {@code public static final String STAGE_*} 常量。 */
    private static List<Field> aiStructuredOutputServiceStageFields() {
        List<Field> out = new ArrayList<>();
        for (Field f : AiStructuredOutputService.class.getDeclaredFields()) {
            int m = f.getModifiers();
            if (Modifier.isStatic(m) && Modifier.isFinal(m)
                    && f.getType() == String.class && f.getName().startsWith("STAGE_")) {
                out.add(f);
            }
        }
        assertTrue(out.size() >= 9,
                "应至少枚举到 9 个 STAGE_* 常量，实际 " + out.size() + " 个——反射没取到就等于判据空转");
        return out;
    }

    /** 从 {@code src/main/resources/application.yml} 读出 {@code max-retries} 下的键集合。 */
    private static Set<String> maxRetriesKeysFromYml() {
        List<PropertySource<?>> sources;
        try {
            sources = new YamlPropertySourceLoader()
                    .load("application.yml", new ClassPathResource("application.yml"));
        } catch (IOException e) {
            throw new AssertionError("读不了 application.yml", e);
        }
        Set<String> keys = new LinkedHashSet<>();
        for (PropertySource<?> ps : sources) {
            if (!(ps instanceof EnumerablePropertySource<?> eps)) {
                continue;
            }
            for (String name : eps.getPropertyNames()) {
                if (name != null && name.startsWith(RETRIES_PREFIX)) {
                    String suffix = name.substring(RETRIES_PREFIX.length());
                    if (!suffix.isBlank()) {
                        keys.add(suffix);
                    }
                }
            }
        }
        assertTrue(keys.size() >= 9,
                "从 application.yml 解析出的 max-retries 键少于 9 个，解析方式可能失效：" + keys);
        return keys;
    }
}
