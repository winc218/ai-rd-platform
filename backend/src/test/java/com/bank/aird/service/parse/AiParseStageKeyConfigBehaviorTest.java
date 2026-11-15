package com.bank.aird.service.parse;

import com.bank.aird.ai.model.SpecReviewDraft;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.AiParseConfig;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「配置真的接上了」的行为断言——{@code AiParseStageKeyConfigTest} 的字符串层断言证明不了这件事。
 *
 * <p><b>为什么必须单独一个类</b>：那个类回答的是「{@code stageKey} 的返回值在 yml 里有对应键吗」，
 * 它读文件、比字符串，全程不碰 {@code AiParseConfig#maxRetriesFor}。而这批缺陷的失效点恰好在
 * 中间那一跳：<b>键名对了，但取值的代码路径没走到</b>。本类只问一件事——把配置设成一个
 * 不等于默认值的数，跑一次真实的解析重试，重试次数是不是那个数。</p>
 *
 * <p><b>为什么期望值必须是 5 而不是 3</b>：3 是失败路径的回退值
 * （{@code AiParseConfig#maxRetriesFor} 取不到键时 {@code return Math.max(0, defaultMaxRetries)}，
 * 而 {@code defaultMaxRetries} 的字段初值就是 3）。用 3 做期望值等于「这条测不测都能过」——
 * 无论配置接没接上，结果都是 3。<b>只有取一个非 3 的值，绿才代表「配置生效」</b>。</p>
 */
class AiParseStageKeyConfigBehaviorTest {

    private static final String SPEC_REVIEW_KEY = "spec-review";

    private AiStructuredOutputService service(AiParseConfig cfg) {
        return new AiStructuredOutputService(
                new ResilientJsonParser(cfg),
                new ParseQualityRecorder(null, cfg, new IdGenerator()),
                new AiPromptEnhancer(),
                cfg);
    }

    /** 造一个「配了 spec-review 键、没配 default」的环境，让回退值保持字段初值 3。 */
    private MockEnvironment envWithSpecReviewRetries(int n) {
        return new MockEnvironment()
                .withProperty("app.ai.parse.max-retries." + SPEC_REVIEW_KEY, String.valueOf(n));
    }

    /**
     * 第一跳：{@code stageKey(STAGE_SPEC_REVIEW)} 的返回值拿去 {@code maxRetriesFor}，
     * 必须取到配置的 5，而不是回退的 3。
     */
    @Test
    void specReviewKeyResolvesThroughMaxRetriesFor() {
        AiParseConfig cfg = new AiParseConfig(envWithSpecReviewRetries(5));
        AiStructuredOutputService svc = service(cfg);

        String key = svc.stageKey(AiStructuredOutputService.STAGE_SPEC_REVIEW);
        assertEquals(SPEC_REVIEW_KEY, key, "应走到连字符键");
        assertEquals(5, cfg.maxRetriesFor(key),
                "maxRetriesFor 取不到 app.ai.parse.max-retries.spec-review 时会静默回退 default=3；"
                        + "这里期望 5，拿到 3 就说明配置没接上");
        // 反向控制：下划线键在 yml / 环境里都不存在，必须回退 3——否则上面的 5 可能只是巧合
        assertEquals(3, cfg.maxRetriesFor("spec_review"),
                "下划线键必须取不到（回退 3），否则「连字符 vs 下划线」这个区别本身不成立");
    }

    /**
     * 第二跳（真正的行为断言）：跑一次真实的解析重试，重试次数必须等于配置值。
     *
     * <p>这是整条链路 end-to-end 的证明：{@code parseStage(stage)} → {@code runChain}
     * → {@code stageKey(stage)} → {@code maxRetriesFor(key)} → 重试循环上限。
     * 任何一跳断掉，重试次数都会退回 3。</p>
     */
    @Test
    void specReviewRetryLoopUsesConfiguredLimitOfFive() {
        AiParseConfig cfg = new AiParseConfig(envWithSpecReviewRetries(5));
        AiStructuredOutputService svc = service(cfg);

        AtomicInteger calls = new AtomicInteger();
        AiReinvoker alwaysBad = (err, attempt) -> {
            calls.incrementAndGet();
            return "仍不是 JSON";
        };
        AiStructuredOutputService.StageParseResult<SpecReviewDraft> result = svc.parseStage(
                AiStructuredOutputService.STAGE_SPEC_REVIEW, null, "mock",
                "这不是 JSON", SpecReviewDraft.class, alwaysBad);

        assertEquals(5, calls.get(),
                "③ 预评审的重试上限必须来自 app.ai.parse.max-retries.spec-review=5；"
                        + "拿到 3 说明 stageKey 落到 default 分支（spec_review），配置被静默忽略");
        assertEquals(ResilientJsonParser.LEVEL_UNRESOLVED, result.level());
        assertTrue(result.retried(), "重试过就必须标记 retried");
    }

    /** 上限换成 1 再验一次：证明这个数是从配置读来的，不是恰好撞上某个写死的数。 */
    @Test
    void specReviewRetryLoopFollowsConfiguredLimitOfOne() {
        AiParseConfig cfg = new AiParseConfig(envWithSpecReviewRetries(1));
        AiStructuredOutputService svc = service(cfg);

        AtomicInteger calls = new AtomicInteger();
        AiReinvoker alwaysBad = (err, attempt) -> {
            calls.incrementAndGet();
            return "仍不是 JSON";
        };
        svc.parseStage(AiStructuredOutputService.STAGE_SPEC_REVIEW, null, "mock",
                "这不是 JSON", SpecReviewDraft.class, alwaysBad);

        assertEquals(1, calls.get(), "配成 1 就必须只重试 1 次；又是 3 说明根本没读配置");
    }

    /**
     * 把失效机制本身钉住：删掉 {@code case STAGE_SPEC_REVIEW -> "spec-review"} 之后，
     * {@code stageKey} 落到 {@code default -> stage.toLowerCase(Locale.ROOT)} 得到
     * {@code spec_review}，取不到值 → 回退 3。本方法让变异时红的<b>原因</b>可读，
     * 而不只是「期望 5 实际 3」。
     */
    @Test
    void defaultBranchWouldProduceUnderscoreKeyAndFallBackToThree() {
        AiParseConfig cfg = new AiParseConfig(envWithSpecReviewRetries(5));

        String fallbackKey = AiStructuredOutputService.STAGE_SPEC_REVIEW.toLowerCase(Locale.ROOT);
        assertEquals("spec_review", fallbackKey, "default 分支的实际产物是下划线形式");
        assertEquals(3, cfg.maxRetriesFor(fallbackKey),
                "下划线键取不到值 → 回退 3。这就是「结果对、理由错」的全部机制");
        assertEquals(5, cfg.maxRetriesFor(SPEC_REVIEW_KEY), "而正确的键取到 5");
        assertTrue(!fallbackKey.equals(SPEC_REVIEW_KEY));
    }

    // ---------- `spec` 那个键：它到底会不会被读到 ----------

    /**
     * {@code app.ai.parse.max-retries.spec} 的注释说「② 需规生成是纯 Markdown，不经分级解析链；
     * 此键仅为兼容保留」。<b>注释不是证据</b>，这里查证。
     *
     * <p>结论分两半，两半都要成立才算「不会被读到」：</p>
     * <ol>
     *   <li>{@code stageKey(STAGE_SPEC_GENERATE)} 确实返回 {@code "spec"}，且
     *       {@code maxRetriesFor} 也确实能取到它——也就是说<b>这个键是活的</b>。
     *       所以「兼容保留」不是无害的历史残留：一旦将来有人给 ② 挂上解析链，
     *       它会立刻开始生效（且生效的是别人在 yml 里填的那个数）。</li>
     *   <li>当前 {@code src/main/java} 里<b>没有任何一处</b>把 {@code STAGE_SPEC_GENERATE}
     *       传给 {@code parseStage}/{@code parseStageList}。读 {@code maxRetriesFor} 的唯一
     *       入口是 {@code runChain}，而它只被这两个方法调用。所以今天取不到。</li>
     * </ol>
     *
     * <p><b>为什么第 2 半要扫源码</b>：「没有调用点」是结构事实，运行期断言无法表达
     * （你无法在 JVM 里证明某段代码从不被调用）。本仓库已有先例——
     * {@code com.bank.aird.infra.NoDeadParameterTest} 同样是扫源码。</p>
     */
    @Test
    void specKeyIsLiveButNoParseChainCallSitePassesSpecGenerate() throws IOException {
        // 前半：键是活的，能被取到
        AiParseConfig cfg = new AiParseConfig(
                new MockEnvironment().withProperty("app.ai.parse.max-retries.spec", "7"));
        AiStructuredOutputService svc = service(cfg);
        assertEquals("spec", svc.stageKey(AiStructuredOutputService.STAGE_SPEC_GENERATE));
        assertEquals(7, cfg.maxRetriesFor("spec"),
                "这个键确实能被 maxRetriesFor 取到——它不是死配置，只是今天没有调用点喂它");

        // 后半：今天没有调用点把它喂进去
        List<String> offenders = new ArrayList<>();
        int scanned = 0;
        for (Path file : mainJavaFiles()) {
            String code = stripComments(Files.readString(file, StandardCharsets.UTF_8));
            scanned++;
            Matcher m = PARSE_CHAIN_CALL.matcher(code);
            while (m.find()) {
                if (m.group(1).contains("STAGE_SPEC_GENERATE")) {
                    offenders.add(file.toString().replace('\\', '/') + " → "
                            + m.group(0).replaceAll("\\s+", " "));
                }
            }
        }
        assertTrue(scanned > 100, "扫到的源文件太少（" + scanned + "），路径可能没定对");
        assertTrue(offenders.isEmpty(),
                "有调用点把 STAGE_SPEC_GENERATE 传给了解析链，那么 app.ai.parse.max-retries.spec "
                        + "就不再是「仅为兼容保留」的键，而是真的会生效：\n  "
                        + String.join("\n  ", offenders));
    }

    /** 正向控制：扫描器必须能真的抓到调用点，否则上一条恒绿。 */
    @Test
    void scannerFlagsASyntheticSpecGenerateCallSite() {
        String sample = "svc.parseStage(AiStructuredOutputService.STAGE_SPEC_GENERATE,\n"
                + "        id, model, raw, Foo.class, null, false);\n";
        Matcher m = PARSE_CHAIN_CALL.matcher(stripComments(sample));
        assertTrue(m.find(), "扫描器没匹配到人造调用点，说明判据空转");
        assertTrue(m.group(1).contains("STAGE_SPEC_GENERATE"));
    }

    // ---------- 工具 ----------

    /** {@code parseStage(...)} / {@code parseStageList(...)} 调用，捕获括号内实参。 */
    private static final Pattern PARSE_CHAIN_CALL =
            Pattern.compile("(?:parseStage|parseStageList)\\s*\\(([^;]*?)\\)\\s*[;,]");

    /** 把注释替换成空格（保留换行），避免注释里提到 STAGE_SPEC_GENERATE 造成误报。 */
    static String stripComments(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int i = 0;
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                while (i < n && src.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                out.append("  ");
                i += 2;
                while (i + 1 < n && !(src.charAt(i) == '*' && src.charAt(i + 1) == '/')) {
                    out.append(src.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i + 1 < n) {
                    out.append("  ");
                    i += 2;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static List<Path> mainJavaFiles() {
        for (Path root : List.of(Path.of("src", "main", "java"), Path.of("backend", "src", "main", "java"))) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> s = Files.walk(root)) {
                List<Path> out = s.filter(p -> p.toString().endsWith(".java")).sorted().toList();
                if (!out.isEmpty()) {
                    return out;
                }
            } catch (IOException e) {
                throw new AssertionError("扫描源码目录失败：" + root, e);
            }
        }
        throw new AssertionError("找不到 src/main/java，工作目录是 " + Path.of("").toAbsolutePath());
    }
}
