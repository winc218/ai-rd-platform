package com.bank.aird.dto.system;

/**
 * 数据库运行状态只读视图（接口 {@code GET /api/v1/system/db-status}）。
 *
 * <p><b>定位</b>：系统管理页「数据库状态」页签的数据源，用于回答「当前到底连的是 H2 还是 GoldenDB」
 * 这一排查刚需。数据全部来自运行时（{@code DatabaseMetaData} / Hikari 池 MXBean / Flyway 迁移历史），
 * <b>不读配置表、不缓存、不落库</b>。</p>
 *
 * <p><b>【安全红线 · 必读】本 VO 是显式白名单，且<b>只读</b>：</b></p>
 * <ol>
 *   <li>{@code url} 必须经 {@code DatabaseStatusService#sanitizeJdbcUrl(String)} 脱敏，
 *       剔除 {@code ?} 之后的查询参数、{@code ;} 之后的 H2 参数段以及 {@code user:pass@} 账号口令段，
 *       并兜底把残留的 {@code user=} / {@code password=} 一律替换为 {@code ***}；</li>
 *   <li><b>绝不返回</b>数据库账号、口令、任何密钥；本 VO 也不含「修改连接」字段——
 *       切换数据库只能改环境变量后重启，页面不提供写能力；</li>
 *   <li>任一字段取值失败时对应字段返回 {@code null}（页面显示「—」），<b>不得</b>因单个字段异常而整体 500。</li>
 * </ol>
 *
 * @param databaseProduct 数据库产品名（{@code DatabaseMetaData#getDatabaseProductName()}，如 H2 / MySQL）
 * @param databaseVersion 数据库版本号（{@code getDatabaseProductVersion()}）
 * @param driverName      JDBC 驱动名（{@code getDriverName()}）
 * @param url             JDBC 连接串（<b>已脱敏</b>）
 * @param pool            连接池指标（非 Hikari 池或取不到时为 {@code null}）
 * @param flyway          Flyway 迁移状态（Flyway 未启用或取不到时为 {@code null}）
 * @param tableCount      当前库中的业务表数量（已排除数据库系统 schema）
 * @param uptimeSeconds   当前 JVM 已运行秒数（进程启动到现在的时长）
 */
public record DatabaseStatusVO(
        String databaseProduct,
        String databaseVersion,
        String driverName,
        String url,
        PoolVO pool,
        FlywayVO flyway,
        Integer tableCount,
        Long uptimeSeconds) {

    /**
     * 连接池实时指标（HikariCP）。
     *
     * @param active  当前被业务占用的连接数
     * @param idle    空闲连接数
     * @param total   池内连接总数（active + idle）
     * @param max     池上限（{@code maximumPoolSize}）
     * @param waiting 等待获取连接的线程数（0 表示无排队）
     */
    public record PoolVO(Integer active, Integer idle, Integer total, Integer max, Integer waiting) {
    }

    /**
     * Flyway 迁移状态。
     *
     * @param currentVersion 当前数据库已应用到的最高版本（如 {@code 15}；无任何版本时为 {@code null}）
     * @param appliedCount   已应用迁移条数
     * @param pendingCount   待执行迁移条数（正常为 0）
     */
    public record FlywayVO(String currentVersion, Integer appliedCount, Integer pendingCount) {
    }
}
