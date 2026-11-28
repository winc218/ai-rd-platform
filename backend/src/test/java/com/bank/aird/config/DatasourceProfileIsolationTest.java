package com.bank.aird.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 数据源的两个 profile 必须连<b>不同的库</b>：运行期连文件库（重启不丢），测试连内存库（跑完就没了）。
 *
 * <p><b>为什么这条要单独钉</b>：{@code application.yml:11} 一句话同时被两拨人读——
 * 8080 上的真机应用，以及 74 个 {@code @SpringBootTest}。把它从 {@code jdbc:h2:mem:aird}
 * 改成 {@code jdbc:h2:file:./data/aird} 会让测试也连上同一个文件库，后果是：
 * ① 用例之间共享真实的存量数据，断言「查出来是 1 条」会变成「查出来是 37 条」；
 * ② 上一次跑挂留下的半截行污染下一次；③ 文件库有跨进程锁，两个 maven 进程同时跑会直接起不来。
 * 而这三种坏法<b>都不是编译错误</b>，会安静地变成一批时红时绿的用例。</p>
 *
 * <p><b>为什么必须是两条断言而不是一条</b>：只钉「主配置是 file」抓不住「测试也连上了 file」，
 * 只钉「测试是 mem」抓不住「主配置还是 mem、重启照样丢配置」。这两件事分别属于两个 profile，
 * 各自失效时另一条照样绿，所以必须各钉一条。</p>
 *
 * <p><b>为什么读文件而不是读 {@code Environment}</b>：与 {@code AiParseStageKeyConfigTest} 同理——
 * 本判据问的是「配置里写了什么」，而不是「当前这个测试上下文解析出了什么」。
 * 读 {@code Environment} 只能看到 test profile 生效后的结果，主配置那一半永远验不到。</p>
 */
class DatasourceProfileIsolationTest {

    private static final String DATASOURCE_URL_KEY = "spring.datasource.url";

    /** 读出指定 yml 里的 {@code spring.datasource.url}；文件里没写该键时返回 {@code null}。 */
    private String urlFrom(String yamlFile) throws IOException {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader()
                .load(yamlFile, new ClassPathResource(yamlFile));
        for (PropertySource<?> source : sources) {
            Object value = source.getProperty(DATASOURCE_URL_KEY);
            if (value != null) {
                return value.toString();
            }
        }
        return null;
    }

    /**
     * 运行期必须是文件库。
     *
     * <p>{@code DB_CLOSE_DELAY=-1} 这类内存库参数是「JVM 活着就一直留着」，
     * 而 8080 上真正的代价是：<b>模型配置（含 API key）存在这张库里，每次重启就没了</b>，
     * 今天为此重录三次。文件库是唯一不需要改代码就能让它留下来的办法。</p>
     */
    @Test
    @DisplayName("运行期数据源是文件库，不是内存库——重启不许丢配置")
    void runtimeDatasourceIsFile() throws IOException {
        String url = urlFrom("application.yml");

        assertTrue(url != null, "application.yml 里必须显式写 spring.datasource.url，不能靠默认值");
        // 接受 file: 与 wr: 两种前缀——它们都是 H2 的本地文件库，差别只在「是否用
        // Files.isWritable 探测可写性」（wr: 由 H2WritablePathBootstrap 注册，成因见该类注释）。
        // 这条断言守的是「文件库而非内存库」，不是「前缀必须叫 file:」。
        assertTrue(url.startsWith("jdbc:h2:file:") || url.startsWith("jdbc:h2:wr:"),
                "运行期数据源必须是 H2 本地文件库（file: 或 wr: 前缀），实际=" + url
                        + "\n内存库的后果是模型配置与 API key 每次重启清空，用户已为此重录三次。");
        assertFalse(url.contains(":mem:"),
                "文件库 URL 里不该再出现 :mem: 段，实际=" + url);
    }

    /**
     * 测试必须仍然连内存库。
     *
     * <p>这条断言的失败模式是「整批用例开始连真实文件库」——不会报错，只会让断言里的
     * 数字和跑的顺序有关。所以它必须显式写在 {@code application-test.yml} 里，
     * 而不是依赖「主配置恰好还是 mem」这个巧合。</p>
     */
    @Test
    @DisplayName("测试 profile 显式覆盖回内存库，不与运行期共用一个文件")
    void testProfileOverridesBackToMemory() throws IOException {
        String url = urlFrom("application-test.yml");

        assertTrue(url != null,
                "application-test.yml 必须显式覆盖 spring.datasource.url。"
                        + "\n一旦主配置改成文件库而这里没覆盖，74 个 @SpringBootTest 会全部连上"
                        + "8080 正在用的那个库：用例之间共享存量数据、上次跑挂的行污染下次、"
                        + "两个 maven 进程同时跑时直接撞文件锁。这三种坏法都不报编译错，只会让用例时红时绿。");
        assertTrue(url.contains(":mem:"),
                "测试 profile 必须用内存库，实际=" + url);
    }
}
