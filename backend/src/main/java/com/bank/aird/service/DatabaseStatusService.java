package com.bank.aird.service;

import com.bank.aird.dto.system.DatabaseStatusVO;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.lang.management.ManagementFactory;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Locale;

/**
 * 数据库运行状态只读服务（{@code GET /api/v1/system/db-status}）。
 *
 * <p><b>数据来源</b>：全部取自<b>运行时</b>，不读配置表、不缓存：</p>
 * <ol>
 *   <li>库信息：{@link DataSource} → {@link Connection#getMetaData()}（产品名 / 版本 / 驱动 / URL）；</li>
 *   <li>连接池：{@link HikariDataSource} 的 {@link HikariPoolMXBean}（活跃 / 空闲 / 总数 / 上限 / 等待）；
 *       DataSource 不是 Hikari 实现时<b>优雅降级</b>为 {@code null}，绝不 {@code ClassCastException}；</li>
 *   <li>Flyway：{@link Flyway#info()} 的 {@code current()} / {@code applied()} / {@code pending()}；</li>
 *   <li>表数量：{@link DatabaseMetaData#getTables(String, String, String, String[])}（排除系统 schema，
 *       并按 {@code TABLE} 类型过滤，大小写不敏感）；</li>
 *   <li>运行时长：{@link ManagementFactory#getRuntimeMXBean()} 的 uptime（进程启动至今）。</li>
 * </ol>
 *
 * <p><b>【可用性红线】</b>本服务的职责是「排查入口」，<b>自身不得成为新的故障点</b>：
 * 每个字段独立 try/catch，任一取值失败只把该字段置为 {@code null} 并打 WARN，
 * 页面仍能打开（显示「—」），不会因为数据库抖动/权限不足返回 500。</p>
 *
 * <p><b>【安全红线】</b>本服务<b>只读</b>，不提供任何修改连接的能力；
 * {@link #sanitizeJdbcUrl(String)} 负责剔除账号口令与参数段，保证 URL 外泄时不含敏感信息。</p>
 */
@Service
public class DatabaseStatusService {

    private static final Logger log = LoggerFactory.getLogger(DatabaseStatusService.class);

    /**
     * 需要排除的系统 schema（小写比较）。H2 的 {@code INFORMATION_SCHEMA} 在
     * {@code DATABASE_TO_LOWER=TRUE} 下为小写；MySQL 系为 {@code information_schema} /
     * {@code performance_schema} / {@code mysql} / {@code sys}。
     */
    private static final String[] SYSTEM_SCHEMAS = {
            "information_schema", "performance_schema", "mysql", "sys",
            "pg_catalog", "pg_toast"
    };

    /** JDBC 元数据中「表」的类型名（排除 VIEW / SYSTEM TABLE 等）。 */
    private static final String[] TABLE_TYPES = {"TABLE"};

    private final DataSource dataSource;

    /**
     * Flyway 以「可选依赖」方式注入：单元测试或裁剪场景下可能没有 Flyway bean，
     * 此时 {@code flyway} 字段返回 {@code null}，不影响接口可用性。
     */
    private final ObjectProvider<Flyway> flywayProvider;

    public DatabaseStatusService(DataSource dataSource, ObjectProvider<Flyway> flywayProvider) {
        this.dataSource = dataSource;
        this.flywayProvider = flywayProvider;
    }

    /**
     * 读取当前数据库运行状态（只读，逐字段容错）。
     *
     * @return 数据库状态视图；单字段失败时为 {@code null}，不会抛异常
     */
    public DatabaseStatusVO current() {
        String databaseProduct = null;
        String databaseVersion = null;
        String driverName = null;
        String url = null;
        Integer tableCount = null;

        // 一次连接内取完元数据与表数量（getConnection 失败时以上字段全部保持 null）
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData metaData = connection.getMetaData();
            databaseProduct = safely(metaData::getDatabaseProductName, "databaseProduct");
            databaseVersion = safely(metaData::getDatabaseProductVersion, "databaseVersion");
            driverName = safely(metaData::getDriverName, "driverName");
            url = sanitizeJdbcUrl(safely(metaData::getURL, "url"));
            tableCount = safely(() -> countTables(connection), "tableCount");
        } catch (Exception ex) {
            log.warn("读取数据库连接/元数据失败，db-status 将降级返回部分字段：{}", ex.getMessage());
        }

        return new DatabaseStatusVO(
                databaseProduct,
                databaseVersion,
                driverName,
                url,
                pool(),
                flyway(),
                tableCount,
                uptimeSeconds());
    }

    // ---------- 连接池 ----------

    /**
     * 连接池实时指标。
     *
     * <p>DataSource 不是 {@link HikariDataSource}（或池尚未初始化、MXBean 不可用）时返回 {@code null}，
     * 由页面显示「—」，<b>不做类型强转</b>，因此不会抛 {@code ClassCastException}。</p>
     *
     * @return 池指标；不可用时为 {@code null}
     */
    private DatabaseStatusVO.PoolVO pool() {
        if (!(dataSource instanceof HikariDataSource hikariDataSource)) {
            return null;
        }
        try {
            HikariPoolMXBean poolMXBean = hikariDataSource.getHikariPoolMXBean();
            if (poolMXBean == null) {
                // 池未启动（懒初始化）时为 null，属正常情况
                return null;
            }
            return new DatabaseStatusVO.PoolVO(
                    poolMXBean.getActiveConnections(),
                    poolMXBean.getIdleConnections(),
                    poolMXBean.getTotalConnections(),
                    hikariDataSource.getMaximumPoolSize(),
                    poolMXBean.getThreadsAwaitingConnection());
        } catch (Exception ex) {
            log.warn("读取 Hikari 连接池指标失败，pool 字段降级为 null：{}", ex.getMessage());
            return null;
        }
    }

    // ---------- Flyway ----------

    /**
     * Flyway 迁移状态（{@code current()} / {@code applied()} / {@code pending()}）。
     *
     * @return 迁移状态；Flyway 未启用或取不到时为 {@code null}
     */
    private DatabaseStatusVO.FlywayVO flyway() {
        Flyway flyway = flywayProvider.getIfAvailable();
        if (flyway == null) {
            return null;
        }
        try {
            MigrationInfoService infoService = flyway.info();
            MigrationInfo current = infoService.current();
            String currentVersion = (current == null || current.getVersion() == null)
                    ? null : current.getVersion().getVersion();
            return new DatabaseStatusVO.FlywayVO(
                    currentVersion,
                    infoService.applied().length,
                    infoService.pending().length);
        } catch (Exception ex) {
            log.warn("读取 Flyway 迁移状态失败，flyway 字段降级为 null：{}", ex.getMessage());
            return null;
        }
    }

    // ---------- 表数量 ----------

    /**
     * 统计当前库中的业务表数量。
     *
     * <p>口径：{@code TABLE} 类型、且 schema 不属于系统 schema。不传 schemaPattern 而改由
     * {@link #isSystemSchema(String)} 过滤，是因为 MySQL 的 {@code Connection#getSchema()} 返回库名，
     * 直接用作 schemaPattern 会把 {@code TABLE_SCHEM}（MySQL 侧为 null）过滤成 0 张表。</p>
     *
     * @param connection 已打开的连接
     * @return 表数量
     * @throws SQLException 元数据读取失败
     */
    private int countTables(Connection connection) throws SQLException {
        int count = 0;
        String catalog;
        try {
            catalog = connection.getCatalog();
        } catch (SQLException ex) {
            catalog = null;
        }
        DatabaseMetaData metaData = connection.getMetaData();
        try (ResultSet tables = metaData.getTables(catalog, null, "%", TABLE_TYPES)) {
            while (tables.next()) {
                if (isSystemSchema(tables.getString("TABLE_SCHEM"))) {
                    continue;
                }
                count++;
            }
        }
        return count;
    }

    /**
     * 判断 schema 是否属于数据库自身的系统 schema（大小写不敏感）。
     *
     * @param schema 表所属 schema（可为 {@code null}）
     * @return 系统 schema 返回 {@code true}
     */
    private boolean isSystemSchema(String schema) {
        if (schema == null) {
            return false;
        }
        String normalized = schema.trim().toLowerCase(Locale.ROOT);
        for (String systemSchema : SYSTEM_SCHEMAS) {
            if (systemSchema.equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    // ---------- 运行时长 ----------

    /**
     * 当前 JVM 已运行秒数（进程启动至今；与「数据库运行时长」区分，页面标注为「应用运行时长」）。
     *
     * @return 秒数；读取失败时为 {@code null}
     */
    private Long uptimeSeconds() {
        return safely(() -> ManagementFactory.getRuntimeMXBean().getUptime() / 1000L, "uptimeSeconds");
    }

    // ---------- 工具 ----------

    /**
     * 单字段容错取值：异常不外抛，只打 WARN 并返回 {@code null}。
     *
     * @param supplier 取值逻辑（允许抛受检异常，如 {@link SQLException}）
     * @param field    字段名（仅用于日志）
     * @param <T>      返回类型
     * @return 取值结果；异常时为 {@code null}
     */
    private <T> T safely(ThrowingSupplier<T> supplier, String field) {
        try {
            return supplier.get();
        } catch (Exception ex) {
            log.warn("读取数据库状态字段 {} 失败，降级为 null：{}", field, ex.getMessage());
            return null;
        }
    }

    /**
     * 允许抛出受检异常的取值函数式接口。
     *
     * <p>JDBC 元数据取值会抛 {@link SQLException}，标准 {@link Supplier} 无法承载，
     * 故自定义此接口交给 {@link #safely(ThrowingSupplier, String)} 统一兜底。</p>
     *
     * @param <T> 返回类型
     */
    @FunctionalInterface
    private interface ThrowingSupplier<T> {

        /**
         * 取值。
         *
         * @return 值
         * @throws Exception 任何取值异常（由调用方兜底）
         */
        T get() throws Exception;
    }

    /**
     * JDBC URL 脱敏。
     *
     * <p>处理顺序：① 截断 {@code ?} 查询参数段与 {@code ;} H2 参数段（口令/SSL/时区等细节一律不外露）；
     * ② 抹掉 {@code //user:password@host} 中的账号口令段；③ 兜底把残留的
     * {@code user=} / {@code password=} / {@code pwd=} 值替换为 {@code ***}。</p>
     *
     * @param rawUrl 原始 JDBC URL（可为 {@code null}）
     * @return 脱敏后的 URL（仅保留 {@code jdbc:子协议://host:port/database}）；入参为空时返回 {@code null}
     */
    static String sanitizeJdbcUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        String url = rawUrl.trim();

        // ① 截断参数段（? 为 MySQL 风格，; 为 H2 风格的属性分隔符）
        int cut = url.length();
        int questionMark = url.indexOf('?');
        if (questionMark >= 0 && questionMark < cut) {
            cut = questionMark;
        }
        int semicolon = url.indexOf(';');
        if (semicolon >= 0 && semicolon < cut) {
            cut = semicolon;
        }
        url = url.substring(0, cut);

        // ② 抹掉 user:password@ 段
        int schemeEnd = url.indexOf("//");
        if (schemeEnd >= 0) {
            int at = url.indexOf('@', schemeEnd + 2);
            if (at >= 0) {
                url = url.substring(0, schemeEnd + 2) + url.substring(at + 1);
            }
        }

        // ③ 兜底打码：任何残留的 user= / password= / pwd= 一律替换为 ***
        return url.replaceAll("(?i)(username|user|password|pwd)=[^&;]*", "$1=***");
    }
}
