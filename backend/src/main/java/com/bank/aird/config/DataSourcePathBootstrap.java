package com.bank.aird.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * <b>H2 数据库文件路径确定化</b>：把 {@code app.data.dir} 解析成绝对路径、必要时从旧库迁移、
 * 并把「这次到底连的是哪个文件」打进启动日志。
 *
 * <p><b>为什么需要它（实测事故，不是预防性设计）</b>：原来的 URL 是相对路径
 * {@code jdbc:h2:file:./data/aird}，而相对路径是相对<b>进程 cwd</b> 的——从 {@code backend/}
 * 启动落在 {@code backend/data/}，从仓库根启动落在 {@code data/}。同一台机器上同时跑两个实例，
 * 就真的连了两个库，现场表现是「数据凭空消失」。这类问题不报错、不告警，只能靠猜 cwd 才发现。</p>
 *
 * <p><b>为什么是 {@link ApplicationListener} 而不是 {@code @Component}</b>：
 * 必须赶在 <b>DataSource Bean 创建之前</b>执行——一旦 Hikari 先连上新路径，H2 会立刻在那个
 * 路径建一个空库，随后「新路径没有库」这个前提就不成立了，旧库再也迁不过来（数据看起来就丢了）。
 * {@code @Component} 在上下文 refresh 阶段才被创建，太晚。监听
 * {@link ApplicationEnvironmentPreparedEvent} 则发生在容器 refresh 之前。</p>
 *
 * <p><b>为什么 order 是 {@link Ordered#LOWEST_PRECEDENCE}</b>：日志系统由
 * {@code LoggingApplicationListener}（{@code HIGHEST_PRECEDENCE + 20}）初始化，排在它后面
 * 才能保证这里打出的「H2 数据文件」真的出现在日志里，而不是被之后的初始化抹掉。</p>
 *
 * <p><b>注册方式</b>：{@code META-INF/spring.factories} 的
 * {@code org.springframework.context.ApplicationListener} 键（{@code @Component} 收不到这个事件）。</p>
 *
 * <p><b>内存库场景直接跳过</b>（test profile 的 {@code jdbc:h2:mem:}）：那里没有文件可迁移，
 * 也不该在开发者机器上莫名创建目录。</p>
 */
public class DataSourcePathBootstrap implements ApplicationListener<ApplicationEnvironmentPreparedEvent>, Ordered {

    /** 数据目录配置键（application.yml 里定义默认值）。 */
    public static final String DATA_DIR_PROPERTY = "app.data.dir";

    /** H2 库文件名（H2 2.x 的默认后缀）。 */
    public static final String DB_FILE_NAME = "aird.mv.db";

    private static final String PROPERTY_SOURCE_NAME = "airdDataSourcePath";
    private static final Logger log = LoggerFactory.getLogger(DataSourcePathBootstrap.class);

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        ConfigurableEnvironment env = event.getEnvironment();

        String url = env.getProperty("spring.datasource.url");
        if (url != null && url.contains(":mem:")) {
            log.debug("数据源为内存库（{}），跳过 H2 文件路径处理", url);
            return;
        }

        Path dataDir = resolveDataDir(env.getProperty(DATA_DIR_PROPERTY));

        // 覆盖回环境：让 ${app.data.dir} 在 JDBC URL 里是「绝对路径 + 正斜杠」。
        // 正斜杠是必须的：Windows 的 user.home 带反斜杠，H2 URL 里混着反斜杠容易出歧义。
        env.getPropertySources().addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME,
                Map.of(DATA_DIR_PROPERTY, jdbcSafe(dataDir))));

        Path dbFile = dataDir.resolve(DB_FILE_NAME).toAbsolutePath().normalize();
        // 这行是排障入口：用户报「数据没了」时，先比对两个实例各自打印的这个路径
        log.info("H2 数据文件: {}", dbFile);

        try {
            Files.createDirectories(dataDir);
        } catch (IOException e) {
            log.error("创建数据目录失败：{}（{}）", dataDir, e.getMessage());
        }

        List<Path> legacy = existingLegacyDbs();
        migrateIfMissing(dbFile, legacy);
        warnIfMultipleDbs(dbFile, legacy);
    }

    /**
     * 解析数据目录：默认 {@code ${user.home}/.aird/data}，转绝对路径并归一。
     *
     * @param raw 配置值（可空）
     * @return 绝对且已归一的目录路径
     */
    static Path resolveDataDir(String raw) {
        String value = (raw == null || raw.isBlank())
                ? Paths.get(System.getProperty("user.home", "."), ".aird", "data").toString()
                : raw.trim();
        return Paths.get(value).toAbsolutePath().normalize();
    }

    /** 路径转 JDBC 友好形式（正斜杠）。 */
    static String jdbcSafe(Path path) {
        return path.toString().replace('\\', '/');
    }

    /**
     * 旧库候选位置（按 cwd 推导，覆盖「从仓库根起」与「从 backend/ 起」两种常见启动方式）。
     *
     * @return 候选路径（可能不存在）
     */
    static List<Path> legacyCandidates() {
        Path cwd = Paths.get("").toAbsolutePath().normalize();
        List<Path> candidates = new ArrayList<>();
        candidates.add(cwd.resolve("data").resolve(DB_FILE_NAME));
        candidates.add(cwd.resolve("backend").resolve("data").resolve(DB_FILE_NAME));
        Path parent = cwd.getParent();
        if (parent != null) {
            candidates.add(parent.resolve("data").resolve(DB_FILE_NAME));
        }
        return candidates;
    }

    /** 实际存在的旧库文件（去重、绝对路径）。 */
    static List<Path> existingLegacyDbs() {
        Set<Path> found = new LinkedHashSet<>();
        for (Path candidate : legacyCandidates()) {
            Path abs = candidate.toAbsolutePath().normalize();
            if (Files.isRegularFile(abs)) {
                found.add(abs);
            }
        }
        return new ArrayList<>(found);
    }

    /**
     * 新路径没有库、但旧路径有时，**复制**（不是移动）过去。
     *
     * <p>复制而非移动：迁移逻辑本身可能出错，旧文件留着才能回退。这一点是硬要求——
     * 迁移是一次性、不可重来的操作，不该顺手把用户的唯一一份数据删掉。</p>
     *
     * @param dbFile    目标库文件
     * @param legacyDbs 存在的旧库（第一个被采用）
     * @return 是否发生迁移
     */
    static boolean migrateIfMissing(Path dbFile, List<Path> legacyDbs) {
        if (Files.exists(dbFile) || legacyDbs == null || legacyDbs.isEmpty()) {
            return false;
        }
        Path source = legacyDbs.get(0);
        try {
            if (dbFile.getParent() != null) {
                Files.createDirectories(dbFile.getParent());
            }
            Files.copy(source, dbFile);
            log.warn("已将旧库从 {} 迁入 {}（旧文件保留，可回退；确认无误后可自行删除）",
                    source, dbFile);
            return true;
        } catch (IOException e) {
            log.error("旧库迁移失败：{} → {}（{}）。本次将以空库启动，但旧数据仍在 {}，请人工处理",
                    source, dbFile, e.getMessage(), source);
            return false;
        }
    }

    /**
     * 收集「实际存在的库文件」（目标库 + 旧库候选，去重、绝对路径）。
     *
     * <p>抽出来是为了可断言：告警本身是日志，日志没法在单测里可靠地断言，
     * 但「到底识别出几个库」可以。</p>
     *
     * @param dbFile    本进程使用的库文件
     * @param legacyDbs 旧库候选
     * @return 存在的库文件（按发现顺序去重）
     */
    static List<Path> existingDbsOf(Path dbFile, List<Path> legacyDbs) {
        Set<Path> all = new LinkedHashSet<>();
        all.add(dbFile.toAbsolutePath().normalize());
        if (legacyDbs != null) {
            for (Path p : legacyDbs) {
                all.add(p.toAbsolutePath().normalize());
            }
        }
        return all.stream().filter(Files::isRegularFile).toList();
    }

    /**
     * 同一台机器上存在多个库文件时告警（<b>只告警，不删除</b>）。
     *
     * <p>多个 {@code aird.mv.db} 同时存在，几乎一定是「历史启动方式留下的」或「有实例连了别的库」。
     * 不自动清理的原因：删错一个就是数据丢失，而这件事必须由人确认。
     * </p>
     */
    static void warnIfMultipleDbs(Path dbFile, List<Path> legacyDbs) {
        List<Path> existing = existingDbsOf(dbFile, legacyDbs);
        if (existing.size() > 1) {
            log.warn("检测到 {} 个 H2 数据库文件，可能有实例连了不同的库（本进程使用 {}）：{}。"
                            + "请确认其它实例的数据目录，旧文件确认无误后手工清理",
                    existing.size(), dbFile, existing);
        }
    }

    /** 尽量早（但仍晚于日志初始化）。 */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
