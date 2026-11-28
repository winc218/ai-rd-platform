package com.bank.aird.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.context.ApplicationListener;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * H2 数据文件路径<b>确定化</b>的断言（v1.3）。
 *
 * <p><b>要守的那条线</b>：同一个库不能随进程 cwd 变。原配置是
 * {@code jdbc:h2:file:./data/aird}——从 {@code backend/} 起落在 {@code backend/data/}，
 * 从仓库根起落在 {@code data/}，同一台机器上跑两个实例就真的连了两个库，
 * 现场表现是「数据凭空消失」。</p>
 *
 * <p>这里只测纯函数与配置文本（不起 Spring 上下文）：逻辑是路径推导、迁移、多库检测，
 * 都能直接验；配置文本那几条锁定「默认值来自 {@code ${user.home}}、URL 引用 {@code app.data.dir}」。</p>
 */
class DataSourcePathBootstrapTest {

    private String rawYml(String file, String key) throws IOException {
        return new YamlPropertySourceLoader().load(file, new ClassPathResource(file)).stream()
                .map(source -> source.getProperty(key))
                .filter(v -> v != null)
                .map(Object::toString)
                .findFirst()
                .orElse(null);
    }

    // ---------- 1. 默认目录必须是绝对路径 ----------

    @Test
    void defaultDataDirIsAbsoluteAndJdbcSafe() {
        Path dir = DataSourcePathBootstrap.resolveDataDir(null);

        assertTrue(dir.isAbsolute(), "默认数据目录必须是绝对路径（不能依赖 cwd）：" + dir);
        String jdbc = DataSourcePathBootstrap.jdbcSafe(dir);
        assertFalse(jdbc.contains("\\"), "JDBC URL 里不能有反斜杠：" + jdbc);
        assertTrue(jdbc.startsWith("/") || jdbc.matches("^[A-Za-z]:/.*"),
                "JDBC 路径必须以 / 或盘符开头：" + jdbc);
    }

    @Test
    void relativeDataDirIsResolvedAgainstCwdButMadeAbsolute() {
        Path dir = DataSourcePathBootstrap.resolveDataDir("data/tmp-x");
        assertTrue(dir.isAbsolute(), "相对配置也要归一成绝对路径：" + dir);
        assertTrue(dir.endsWith(Path.of("data", "tmp-x")), "内容不应被改写：" + dir);
    }

    // ---------- 2. 配置文本：默认值来自 ${user.home}，URL 引用 app.data.dir ----------

    @Test
    void applicationYmlPointsToAbsoluteDataDir() throws IOException {
        String dirRaw = rawYml("application.yml", "app.data.dir");
        String urlRaw = rawYml("application.yml", "spring.datasource.url");

        assertTrue(dirRaw != null && dirRaw.contains("${user.home}"),
                "app.data.dir 默认必须基于 ${user.home}（与 cwd 无关），实际=" + dirRaw);
        assertTrue(dirRaw.contains("AIRD_DATA_DIR"),
                "app.data.dir 必须允许 AIRD_DATA_DIR 覆盖，实际=" + dirRaw);
        // 前缀允许 file: 或 wr:（后者只是跳过了 Files.isWritable 探测，仍是本地文件库）；
        // 断言守的是「必须引用 app.data.dir」，不是「前缀必须叫 file:」。
        assertTrue(urlRaw != null
                        && (urlRaw.startsWith("jdbc:h2:file:${app.data.dir}")
                            || urlRaw.startsWith("jdbc:h2:wr:${app.data.dir}")),
                "数据源 URL 必须引用 app.data.dir（否则又回到 cwd 相对路径），实际=" + urlRaw);

        // 模拟 Spring 的占位符解析结果（默认值语义：AIRD_DATA_DIR 未设置 → 用 ${user.home}）
        String resolvedDir = dirRaw.replace("${AIRD_DATA_DIR:", "").replaceAll("}$", "")
                .replace("${user.home}", System.getProperty("user.home"));
        Path dir = DataSourcePathBootstrap.resolveDataDir(resolvedDir);
        String url = urlRaw.replace("${app.data.dir}", DataSourcePathBootstrap.jdbcSafe(dir));

        // 前缀可能是 file: 或 wr:（后者只是跳过 Files.isWritable 探测），断言守的是
        // 「占位符解析后必须落到绝对路径」，所以先剥前缀再判路径本身。
        String pathPart = url.replaceFirst("^jdbc:h2:(file|wr):", "");
        assertTrue(pathPart.startsWith("/") || pathPart.matches("^[A-Za-z]:/.*"),
                "解析后的 JDBC URL 必须是绝对路径（以 / 或盘符开头），实际=" + url);
        assertTrue(url.contains("MODE=MySQL"), "原有连接参数不能丢：" + url);
    }

    // ---------- 3. 旧库迁移：复制，不移动 ----------

    @Test
    void migratesLegacyDbByCopyingAndKeepsOldFile(@TempDir Path tmp) throws IOException {
        Path legacyDir = Files.createDirectories(tmp.resolve("legacy"));
        Path legacy = Files.writeString(legacyDir.resolve("aird.mv.db"), "OLD-DB-CONTENT");
        Path target = tmp.resolve("new").resolve("aird.mv.db");

        boolean migrated = DataSourcePathBootstrap.migrateIfMissing(target, List.of(legacy));

        assertTrue(migrated, "新路径无库、旧路径有库时应发生迁移");
        assertEquals("OLD-DB-CONTENT", Files.readString(target), "内容应完整复制");
        assertTrue(Files.exists(legacy), "旧文件必须保留（迁移出错时还要能回退）");
    }

    @Test
    void doesNotOverwriteExistingNewDb(@TempDir Path tmp) throws IOException {
        Path legacy = Files.writeString(Files.createDirectories(tmp.resolve("legacy")).resolve("aird.mv.db"), "OLD");
        Path target = Files.writeString(Files.createDirectories(tmp.resolve("new")).resolve("aird.mv.db"), "NEWER");

        assertFalse(DataSourcePathBootstrap.migrateIfMissing(target, List.of(legacy)),
                "新路径已有库时不得迁移");
        assertEquals("NEWER", Files.readString(target), "已有库不允许被旧库覆盖");
    }

    @Test
    void noLegacyDbMeansNoMigration(@TempDir Path tmp) {
        Path target = tmp.resolve("new").resolve("aird.mv.db");
        assertFalse(DataSourcePathBootstrap.migrateIfMissing(target, List.of()),
                "没有旧库时不应做任何事");
        assertFalse(Files.exists(target), "不该凭空建出库文件");
    }

    // ---------- 4. 多个库文件 → 告警（只告警） ----------

    @Test
    void detectsMultipleExistingDbs(@TempDir Path tmp) throws IOException {
        Path a = Files.writeString(Files.createDirectories(tmp.resolve("a")).resolve("aird.mv.db"), "A");
        Path b = Files.writeString(Files.createDirectories(tmp.resolve("b")).resolve("aird.mv.db"), "B");
        Path missing = tmp.resolve("c").resolve("aird.mv.db");

        List<Path> existing = DataSourcePathBootstrap.existingDbsOf(a, List.of(a, b, missing));

        assertEquals(2, existing.size(), "应只在两个真实存在的库上报多库：" + existing);
    }

    @Test
    void singleDbDoesNotTriggerWarning(@TempDir Path tmp) throws IOException {
        Path only = Files.writeString(Files.createDirectories(tmp.resolve("a")).resolve("aird.mv.db"), "A");
        assertEquals(1, DataSourcePathBootstrap.existingDbsOf(only, List.of()).size());
    }

    // ---------- 5. 注册：必须经 spring.factories（@Component 收不到这个事件） ----------

    @Test
    void registeredAsApplicationListenerInSpringFactories() {
        List<String> listeners = SpringFactoriesLoader
                .loadFactoryNames(ApplicationListener.class, getClass().getClassLoader()).stream()
                .filter(n -> n.contains("DataSourcePathBootstrap"))
                .collect(Collectors.toList());

        assertEquals(1, listeners.size(),
                "DataSourcePathBootstrap 必须注册在 META-INF/spring.factories 的 "
                        + "org.springframework.context.ApplicationListener 下（@Component 在容器 refresh 之后才创建，"
                        + "那时 Hikari 可能已经在新路径建了空库，旧库再也迁不过来）");
        assertEquals(DataSourcePathBootstrap.class.getName(), listeners.get(0));
    }

    /** 事件监听器的泛型签名必须真的收这个事件，否则注册了也不会被调用。 */
    @Test
    void listenerTargetsEnvironmentPreparedEvent() throws NoSuchMethodException {
        assertEquals(ApplicationEnvironmentPreparedEvent.class,
                DataSourcePathBootstrap.class.getMethod("onApplicationEvent",
                        ApplicationEnvironmentPreparedEvent.class).getParameterTypes()[0]);
    }
}
