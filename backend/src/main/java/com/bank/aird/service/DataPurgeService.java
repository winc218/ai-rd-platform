package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.system.PurgeRequest;
import com.bank.aird.entity.AppMeta;
import com.bank.aird.entity.User;
import com.bank.aird.enums.PurgeDomainEnum;
import com.bank.aird.repository.AppMetaRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/**
 * 数据清除服务（试用期结束一键清理业务数据）。
 *
 * <p><b>设计原则（不可回退）</b>：</p>
 * <ol>
 *   <li><b>范围可选</b>：只清理 {@link PurgeDomainEnum} 中显式勾选的域，未知名直接拒绝；</li>
 *   <li><b>服务端二次校验</b>：确认短语逐字比对 + 当前管理员本人密码 BCrypt 校验 + 域合法性校验；</li>
 *   <li><b>执行前自动备份</b>：勾选备份时先把每域每表全量导出为 JSON（流式写，不全表进内存）；</li>
 *   <li><b>全程审计</b>：删除完成后写入一条 {@code DATA_PURGE} 审计（AUDIT 域最后删，保证本条留存）；</li>
 *   <li><b>永久保护</b>：账号/角色/菜单/模板/Skill/模型配置永不进入任何域的删除清单，
 *       由 {@link #assertTablesNotProtected(String, List)} 双重断言兜底。</li>
 * </ol>
 *
 * <p><b>事务语义与并发互斥（P0 修复点，不可回退）</b>：</p>
 * <ul>
 *   <li>{@link #purge} <b>不再</b>标注 {@code @Transactional}——Spring 的事务提交发生在代理方法
 *       <b>返回之后</b>，若把「释放锁」写在 {@code @Transactional} 方法体内的 {@code finally} 里，
 *       解锁时事务尚未提交，下一个线程立刻进来读到的仍是删除前的数据（互斥形同虚设）。</li>
 *   <li>改为 {@code purgeLock.tryLock()} → {@link TransactionTemplate#execute} → {@code finally unlock()}：
 *       <b>提交（或回滚）发生在释放锁之前</b>，后续线程一定读到已提交状态。</li>
 *   <li>{@link #doPurgeInTransaction} <b>不加</b> {@code @Transactional}（同类自调用不走代理，加了也是失效的，
 *       徒增误导）；事务边界完全由 {@link TransactionTemplate} 掌控，传播行为用默认 REQUIRED。</li>
 *   <li>确认短语 / 密码 / 域合法性等<b>不需要数据库写</b>的前置校验放在锁外，避免无效请求占锁；
 *       密码校验用入参传入的当前登录用户（{@code passwordEncoder.matches}），不查库。</li>
 *   <li><b>已知取舍</b>：备份文件是磁盘产物，数据库事务回滚<b>不会</b>删除已经写出的备份快照；
 *       回执里保留 {@code backupPath} 供人工确认与清理。</li>
 * </ul>
 */
@Service
public class DataPurgeService {

    private static final Logger log = LoggerFactory.getLogger(DataPurgeService.class);

    /** 确认短语（必须逐字等于该值，服务端二次校验）。 */
    public static final String CONFIRM_PHRASE = "清除数据";

    /** 「演示数据播种已封锁」标记的 app_meta 键。 */
    public static final String SEED_DISABLED_KEY = "demo.seed.disabled";

    /** 演示账号白名单（严禁包含 admin）。 */
    private static final List<String> DEMO_USERNAMES = List.of("reqm", "dev", "qa", "biz");

    /** 平台管理员账号名（任何域都不得作为删除目标）。 */
    private static final String ADMIN_USERNAME = "admin";

    /**
     * 永久保护表：任何域都不得包含（DEMO_ACCOUNT 的 users / user_role 白名单行是唯一例外）。
     */
    private static final Set<String> PROTECTED_TABLES = Set.of(
            "users", "sys_role", "menu", "role_menu", "user_role",
            "template", "skill", "skill_version", "model_config");

    /** 合法表名（防止枚举被误改后拼接出非法 SQL）。 */
    private static final Pattern TABLE_NAME_PATTERN = Pattern.compile("[a-z][a-z0-9_]*");

    /** 备份分批读取行数（流式导出，避免全表进内存）。 */
    private static final int BACKUP_BATCH_SIZE = 500;

    private static final DateTimeFormatter BACKUP_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final AuditLogService auditLogService;
    private final AppMetaRepository appMetaRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 显式事务边界（默认传播行为 REQUIRED）。
     *
     * <p>用它而不是 {@code @Transactional} 是为了让<b>提交</b>发生在 {@link #purge} 的
     * {@code finally} 释放锁之前；见类注释「事务语义与并发互斥」。</p>
     */
    private final TransactionTemplate transactionTemplate;

    /** 进程内互斥锁：防并发双提交（拿不到锁直接拒绝 409，不排队、不无限等待）。 */
    private final ReentrantLock purgeLock = new ReentrantLock();

    /** 备份根目录（本地存储目录，测试可替换为临时目录）。 */
    private Path backupBaseDir;

    /** 演示播种配置开关（只用于 seedGuard 展示「重启后是否还会播种」）。 */
    private final boolean seedEnabled;

    public DataPurgeService(JdbcTemplate jdbcTemplate,
                            PasswordEncoder passwordEncoder,
                            AuditLogService auditLogService,
                            AppMetaRepository appMetaRepository,
                            PlatformTransactionManager transactionManager,
                            @Value("${app.storage.local-dir:./data/files}") String localDir,
                            @Value("${app.demo.seed-enabled:true}") boolean seedEnabled) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.auditLogService = auditLogService;
        this.appMetaRepository = appMetaRepository;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.backupBaseDir = Paths.get(localDir).toAbsolutePath().normalize();
        this.seedEnabled = seedEnabled;
        // 启动期自检：后人若把保护表误塞进某个域，应用直接起不来（宁可起不来，也不能悄悄删账号）
        for (PurgeDomainEnum domain : PurgeDomainEnum.values()) {
            assertTablesNotProtected(domain.getCode(), domain.getTables());
        }
    }

    // =====================================================================
    // 一、范围统计 / 预演
    // =====================================================================

    /**
     * 各域当前行数明细（数据维护页初始化用）。
     *
     * <p>逐表 {@code SELECT COUNT(*)}；表不存在（历史库少执行某条迁移）时该行记 0 并标记
     * {@code missing=true}，<b>不让整个接口 500</b>。</p>
     *
     * @return {@code {domains:[{code,name,desc,risk,totalRows,tables:[{table,rows,missing?}]}], totalDomains, totalRows}}
     */
    public Map<String, Object> scope() {
        return buildScope(Arrays.asList(PurgeDomainEnum.values()));
    }

    /**
     * 预演：与 {@link #scope()} 同结构但只统计所选域，<b>不执行任何删除</b>。
     *
     * @param domainCodes 域编码列表
     * @return 所选域的行数明细与合计
     */
    public Map<String, Object> preview(List<String> domainCodes) {
        return buildScope(resolveDomains(domainCodes));
    }

    // =====================================================================
    // 二、执行清除
    // =====================================================================

    /**
     * 执行数据清除（<b>互斥 + 显式事务</b>）。
     *
     * <p>执行顺序刻意写成「锁外校验 → 拿锁 → 事务内干活 → 解锁」：</p>
     * <ol>
     *   <li><b>锁外前置校验</b>：请求非空、确认短语逐字比对、当前管理员密码 BCrypt 校验、域编码合法性。
     *       这些都不写库（密码校验对象是入参传入的当前登录用户），放在锁外可避免无效请求占锁；</li>
     *   <li><b>非阻塞拿锁</b>：{@code tryLock()} 失败立即抛 {@link BusinessException#conflict}（HTTP 409），
     *       <b>绝不</b>{@code lock()} 无限等待；</li>
     *   <li><b>事务内执行</b>：{@link TransactionTemplate#execute} 返回时事务已提交/回滚；</li>
     *   <li><b>解锁</b>：在 {@code finally} 里、事务结束之后执行，保证下一个线程读到的必是已提交数据。</li>
     * </ol>
     *
     * <p><b>已知取舍</b>：备份是磁盘产物，事务回滚不会删除它；回执保留 {@code backupPath} 供人工清理。</p>
     *
     * @param req      请求（domains / confirmPhrase / password / backup）
     * @param operator 当前登录管理员（密码校验的对象是本人）
     * @param ip       调用方 IP（写入审计）
     * @return 执行回执
     */
    public Map<String, Object> purge(PurgeRequest req, User operator, String ip) {
        long startedAt = System.currentTimeMillis();
        // ① 锁外校验：不写库、不占锁
        List<PurgeDomainEnum> domains = validateRequest(req, operator);

        // ② 非阻塞拿锁：拿不到直接 409，不排队（排队会让前端一直转圈，且无法区分「正在执行」）
        if (!purgeLock.tryLock()) {
            throw BusinessException.conflict("已有数据清除任务正在执行，请稍后再试");
        }
        try {
            // ③ 显式事务：execute 正常返回 = 已提交；抛异常 = 已回滚。两者都在 unlock() 之前完成
            Map<String, Object> receipt = transactionTemplate.execute(
                    status -> doPurgeInTransaction(req, operator, ip, domains, startedAt));
            if (receipt == null) {
                throw new IllegalStateException("数据清除事务未返回回执");
            }
            return receipt;
        } finally {
            // ④ 此时事务已提交/回滚，锁才放行（关键顺序，勿调整）
            purgeLock.unlock();
        }
    }

    /**
     * 锁外前置校验（不访问数据库）。
     *
     * <p>密码校验使用<b>入参传入的当前登录用户</b>的 passwordHash，因此无需查库，
     * 可以安全地放在事务与锁之外。</p>
     *
     * @param req      请求
     * @param operator 当前登录管理员
     * @return 校验通过后的域列表（按枚举声明顺序，AUDIT 由调用方最后处理）
     * @throws BusinessException 请求为空 / 短语不符 / 密码缺失或不符 / 域非法
     */
    private List<PurgeDomainEnum> validateRequest(PurgeRequest req, User operator) {
        if (req == null) {
            throw BusinessException.badRequest("请求参数不能为空");
        }
        // ① 确认短语：逐字比对，不做 trim（前端多打空格也应被拒绝）
        if (!CONFIRM_PHRASE.equals(req.getConfirmPhrase())) {
            throw BusinessException.badRequest("确认短语不正确");
        }
        // ② 密码：校验当前登录管理员本人
        String rawPassword = req.getPassword();
        if (rawPassword == null || rawPassword.isEmpty()) {
            throw BusinessException.badRequest("请输入当前账号的登录密码");
        }
        if (operator == null || operator.getPasswordHash() == null
                || !passwordEncoder.matches(rawPassword, operator.getPasswordHash())) {
            throw BusinessException.badRequest("登录密码不正确，无法执行数据清除");
        }
        // ③ 域校验：非空 + 每个编码都必须在枚举内（未知名直接拒绝，不静默忽略）
        return resolveDomains(req.getDomains());
    }

    /**
     * 事务内主体：备份 → 删除 → 重置序列 → 写 app_meta → 写审计。
     *
     * <p><b>不要</b>给本方法加 {@code @Transactional}：同类自调用不经过 Spring 代理，
     * 注解不会生效，只会让人误以为事务边界在这里（真正的边界在 {@link #purge} 的
     * {@link TransactionTemplate}）。</p>
     *
     * <p>顺序与历史实现完全一致：先备份（失败即中止，一行不删）→ 非 AUDIT 域先删、AUDIT 域最后删
     * → 需求域重置编号序列 → 需求/仓库域封锁演示播种 → 最后写本次审计（保证这条留得下来）。</p>
     *
     * @param req      请求（仅使用 backup 开关）
     * @param operator 当前登录管理员（写入审计）
     * @param ip       调用方 IP（写入审计）
     * @param domains  已校验的域列表
     * @param startedAt 请求开始时间戳（毫秒，用于 durationMs）
     * @return 执行回执
     */
    private Map<String, Object> doPurgeInTransaction(PurgeRequest req, User operator, String ip,
                                                     List<PurgeDomainEnum> domains, long startedAt) {
        // ⑤ 执行前备份（磁盘产物，先于删除；失败则中止，不删任何数据）
        String backupPath = null;
        if (req.getBackup() == null || Boolean.TRUE.equals(req.getBackup())) {
            backupPath = backup(domains);
        }

        // ⑥ 删除：非审计域先删，AUDIT 域最后删
        List<Map<String, Object>> domainResults = new ArrayList<>();
        long totalDeleted = 0L;
        for (PurgeDomainEnum domain : domains) {
            if (domain == PurgeDomainEnum.AUDIT) {
                continue;
            }
            long deleted = purgeDomain(domain);
            totalDeleted += deleted;
            domainResults.add(domainResult(domain, deleted));
        }
        if (domains.contains(PurgeDomainEnum.AUDIT)) {
            long deleted = purgeDomain(PurgeDomainEnum.AUDIT);
            totalDeleted += deleted;
            domainResults.add(domainResult(PurgeDomainEnum.AUDIT, deleted));
        }

        // ⑦ 需求编号序列重置（删数据行，不删表）：真实使用后编号从 1 开始
        boolean sequenceReset = false;
        if (domains.contains(PurgeDomainEnum.REQUIREMENT)) {
            jdbcTemplate.update("DELETE FROM code_sequence");
            sequenceReset = true;
        }

        // ⑧ 封死「清完重启又长回来」：需求/仓库域清除后封锁演示数据播种
        boolean seedDisabled = false;
        if (domains.contains(PurgeDomainEnum.REQUIREMENT)
                || domains.contains(PurgeDomainEnum.REPO)) {
            setSeedDisabled(true);
            seedDisabled = true;
        }

        long durationMs = System.currentTimeMillis() - startedAt;

        // ⑨ 写入本次审计（在 AUDIT 域删除之后，保证「本次清除」这条记录留得下来）
        Map<String, Object> detail = new LinkedHashMap<>();
        List<String> codes = domains.stream().map(PurgeDomainEnum::getCode).toList();
        detail.put("domains", codes);
        detail.put("totalDeleted", totalDeleted);
        detail.put("backupPath", backupPath);
        detail.put("sequenceReset", sequenceReset);
        detail.put("seedDisabled", seedDisabled);
        detail.put("durationMs", durationMs);
        detail.put("ip", ip);
        auditLogService.log(null, operator.getId(), operator.getName(),
                "DATA_PURGE", null, null, detail);

        // ⑩ 回执
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("purgedAt", Instant.now().toString());
        receipt.put("operator", operator.getName() + "(" + operator.getUsername() + ")");
        receipt.put("domains", domainResults);
        receipt.put("totalDeleted", totalDeleted);
        receipt.put("backupPath", backupPath);
        receipt.put("durationMs", durationMs);
        receipt.put("sequenceReset", sequenceReset);
        receipt.put("seedDisabled", seedDisabled);
        receipt.put("auditNote", "备份文件为磁盘产物，数据库事务回滚不会删除已生成的备份快照");
        log.info("数据清除完成：operator={} domains={} totalDeleted={} backup={} durationMs={}",
                operator.getUsername(), codes, totalDeleted, backupPath, durationMs);
        return receipt;
    }

    // =====================================================================
    // 三、播种封锁状态 / 恢复
    // =====================================================================

    /**
     * 当前演示数据播种封锁状态。
     *
     * @return {@code {seedDisabled, seedEnabled, willSeedOnRestart}}
     */
    public Map<String, Object> seedGuard() {
        boolean disabled = isSeedDisabled();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("seedDisabled", disabled);
        result.put("seedEnabled", seedEnabled);
        result.put("willSeedOnRestart", seedEnabled && !disabled);
        return result;
    }

    /**
     * 撤销播种封锁（把 {@code demo.seed.disabled} 置为 false）。
     *
     * <p>只改变下次启动的行为，<b>不会在当前进程内立即播种</b>；页面需提示「重启后生效」。</p>
     *
     * @return {@code {seedDisabled:false, message}}
     */
    @Transactional
    public Map<String, Object> restoreSeed() {
        setSeedDisabled(false);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("seedDisabled", false);
        result.put("message", "已恢复演示数据播种，重启后生效");
        return result;
    }

    // =====================================================================
    // 四、内部实现
    // =====================================================================

    /** 读取播种封锁标记。 */
    private boolean isSeedDisabled() {
        return appMetaRepository.findByMetaKey(SEED_DISABLED_KEY)
                .map(m -> "true".equalsIgnoreCase(m.getMetaValue()))
                .orElse(false);
    }

    /** 写入/覆盖播种封锁标记。 */
    private void setSeedDisabled(boolean disabled) {
        AppMeta meta = appMetaRepository.findByMetaKey(SEED_DISABLED_KEY).orElseGet(() -> {
            AppMeta created = new AppMeta();
            created.setMetaKey(SEED_DISABLED_KEY);
            return created;
        });
        meta.setMetaValue(disabled ? "true" : "false");
        meta.setUpdatedAt(Instant.now());
        appMetaRepository.save(meta);
    }

    /**
     * 解析并校验域编码列表。
     *
     * @param codes 请求中的域编码
     * @return 按枚举声明顺序排列的域列表（删除顺序稳定，AUDIT 由调用方最后处理）
     */
    private List<PurgeDomainEnum> resolveDomains(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            throw BusinessException.badRequest("请至少选择一个清理域");
        }
        Set<String> selected = new LinkedHashSet<>();
        for (String raw : codes) {
            if (raw == null || raw.isBlank()) {
                throw BusinessException.badRequest("清理域编码不能为空");
            }
            PurgeDomainEnum domain = PurgeDomainEnum.of(raw);
            if (domain == null) {
                throw BusinessException.badRequest("未知的清理域：" + raw);
            }
            selected.add(domain.getCode());
        }
        return Arrays.stream(PurgeDomainEnum.values())
                .filter(d -> selected.contains(d.getCode()))
                .toList();
    }

    /** 组装域行数明细。 */
    private Map<String, Object> buildScope(List<PurgeDomainEnum> domains) {
        List<Map<String, Object>> domainList = new ArrayList<>();
        long grandTotal = 0L;
        for (PurgeDomainEnum domain : domains) {
            Map<String, Object> dm = new LinkedHashMap<>();
            dm.put("code", domain.getCode());
            dm.put("name", domain.getName());
            dm.put("desc", domain.getDesc());
            dm.put("risk", domain.getRisk());
            List<Map<String, Object>> tables = new ArrayList<>();
            long total = 0L;
            for (String table : domain.getTables()) {
                long rows;
                boolean missing = false;
                try {
                    rows = countRows(domain, table);
                } catch (DataAccessException e) {
                    // 表不存在：记 0 并标记，避免整个接口 500
                    rows = 0L;
                    missing = true;
                    log.warn("统计行数时表不存在，按 0 处理：{}.{}（{}）",
                            domain.getCode(), table, e.getMostSpecificCause().getMessage());
                }
                Map<String, Object> tm = new LinkedHashMap<>();
                tm.put("table", table);
                tm.put("rows", rows);
                if (missing) {
                    tm.put("missing", true);
                }
                tables.add(tm);
                total += rows;
            }
            dm.put("totalRows", total);
            dm.put("tables", tables);
            domainList.add(dm);
            grandTotal += total;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("domains", domainList);
        result.put("totalDomains", domainList.size());
        result.put("totalRows", grandTotal);
        return result;
    }

    /** 单表行数（DEMO_ACCOUNT 按白名单条件统计）。 */
    private long countRows(PurgeDomainEnum domain, String table) {
        assertTableName(table);
        if (domain == PurgeDomainEnum.DEMO_ACCOUNT) {
            if ("users".equals(table)) {
                return queryCount("SELECT COUNT(*) FROM users WHERE username IN (?,?,?,?)",
                        demoArgs());
            }
            if ("user_role".equals(table)) {
                return queryCount("SELECT COUNT(*) FROM user_role WHERE user_id IN"
                        + " (SELECT id FROM users WHERE username IN (?,?,?,?))", demoArgs());
            }
        }
        return queryCount("SELECT COUNT(*) FROM " + table);
    }

    /** 执行 COUNT，返回 0（null 安全）。 */
    private long queryCount(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    /** 删除单个域，返回删除行数（删前统计，表不存在按 0 处理）。 */
    private long purgeDomain(PurgeDomainEnum domain) {
        long deleted = 0L;
        for (String table : domain.getTables()) {
            assertTableName(table);
            if (domain == PurgeDomainEnum.DEMO_ACCOUNT) {
                // 删除前再次断言目标集合不含 admin（白名单是常量，双保险）
                assertNoAdminInTargets(DEMO_USERNAMES);
                deleted += purgeDemoTable(table);
                continue;
            }
            try {
                long before = countRows(domain, table);
                jdbcTemplate.update("DELETE FROM " + table);
                deleted += before;
            } catch (DataAccessException e) {
                log.warn("删除时表不存在，跳过：{}.{}（{}）",
                        domain.getCode(), table, e.getMostSpecificCause().getMessage());
            }
        }
        return deleted;
    }

    /** DEMO_ACCOUNT 域按用户名白名单删除，返回删除行数。 */
    private long purgeDemoTable(String table) {
        if ("user_role".equals(table)) {
            return jdbcTemplate.update("DELETE FROM user_role WHERE user_id IN"
                    + " (SELECT id FROM users WHERE username IN (?,?,?,?))", demoArgs());
        }
        if ("users".equals(table)) {
            return jdbcTemplate.update("DELETE FROM users WHERE username IN (?,?,?,?)", demoArgs());
        }
        throw new IllegalStateException("DEMO_ACCOUNT 域出现未预期的表：" + table);
    }

    /** 白名单参数（4 个演示账号）。 */
    private Object[] demoArgs() {
        return DEMO_USERNAMES.toArray();
    }

    /**
     * 执行前备份：每域每表导出 JSON 到 {@code <local-dir>/backup/purge-<yyyyMMdd-HHmmss>/<DOMAIN>-<table>.json}。
     *
     * @return 备份根目录（绝对路径）
     */
    private String backup(List<PurgeDomainEnum> domains) {
        String stamp = BACKUP_STAMP.format(LocalDateTime.now());
        Path dir = backupBaseDir.resolve("backup").resolve("purge-" + stamp);
        try {
            Files.createDirectories(dir);
            for (PurgeDomainEnum domain : domains) {
                for (String table : domain.getTables()) {
                    writeTableJson(domain, table, dir.resolve(domain.getCode() + "-" + table + ".json"));
                }
            }
            return dir.toString();
        } catch (IOException e) {
            log.error("数据清除备份失败：{}", dir, e);
            throw new BusinessException(500, "备份失败，已中止清除：" + e.getMessage());
        }
    }

    /** 流式导出一张表为 JSON 数组（逐批 queryForList，避免全表进内存）。 */
    private void writeTableJson(PurgeDomainEnum domain, String table, Path file) throws IOException {
        assertTableName(table);
        try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            writer.write("[");
            boolean first = true;
            long offset = 0L;
            while (true) {
                List<Map<String, Object>> rows = queryBackupBatch(domain, table, offset);
                for (Map<String, Object> row : rows) {
                    if (!first) {
                        writer.write(",");
                    }
                    writer.write("\n");
                    writer.write(objectMapper.writeValueAsString(normalizeRow(row)));
                    first = false;
                }
                if (rows.size() < BACKUP_BATCH_SIZE) {
                    break;
                }
                offset += BACKUP_BATCH_SIZE;
            }
            writer.write("\n]\n");
        } catch (DataAccessException e) {
            // 表不存在（历史库少迁移）：写空数组占位，便于核对备份覆盖面
            try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                writer.write("[]\n");
            }
            log.warn("备份跳过不存在的表：{}.{}（{}）",
                    domain.getCode(), table, e.getMostSpecificCause().getMessage());
        }
    }

    /** 取一批备份数据（DEMO_ACCOUNT 按白名单条件）。 */
    private List<Map<String, Object>> queryBackupBatch(PurgeDomainEnum domain, String table, long offset) {
        if (domain == PurgeDomainEnum.DEMO_ACCOUNT) {
            if ("users".equals(table)) {
                return jdbcTemplate.queryForList(
                        "SELECT * FROM users WHERE username IN (?,?,?,?) LIMIT ? OFFSET ?",
                        DEMO_USERNAMES.get(0), DEMO_USERNAMES.get(1), DEMO_USERNAMES.get(2),
                        DEMO_USERNAMES.get(3), BACKUP_BATCH_SIZE, offset);
            }
            if ("user_role".equals(table)) {
                return jdbcTemplate.queryForList(
                        "SELECT * FROM user_role WHERE user_id IN"
                                + " (SELECT id FROM users WHERE username IN (?,?,?,?))"
                                + " LIMIT ? OFFSET ?",
                        DEMO_USERNAMES.get(0), DEMO_USERNAMES.get(1), DEMO_USERNAMES.get(2),
                        DEMO_USERNAMES.get(3), BACKUP_BATCH_SIZE, offset);
            }
        }
        return jdbcTemplate.queryForList("SELECT * FROM " + table + " LIMIT ? OFFSET ?",
                BACKUP_BATCH_SIZE, offset);
    }

    /**
     * 归一化 JDBC 返回值，保证 ObjectMapper 无 JavaTimeModule 也能序列化。
     *
     * <p>时间类型统一转 ISO 字符串、二进制转 Base64，其余保持原样。</p>
     */
    private Map<String, Object> normalizeRow(Map<String, Object> row) {
        Map<String, Object> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof java.sql.Timestamp ts) {
                normalized.put(entry.getKey(), ts.toInstant().toString());
            } else if (value instanceof java.sql.Date d) {
                normalized.put(entry.getKey(), d.toString());
            } else if (value instanceof java.sql.Time t) {
                normalized.put(entry.getKey(), t.toString());
            } else if (value instanceof java.time.temporal.TemporalAccessor) {
                normalized.put(entry.getKey(), value.toString());
            } else if (value instanceof byte[] bytes) {
                normalized.put(entry.getKey(), Base64.getEncoder().encodeToString(bytes));
            } else {
                normalized.put(entry.getKey(), value);
            }
        }
        return normalized;
    }

    /** 构造单域回执。 */
    private Map<String, Object> domainResult(PurgeDomainEnum domain, long deletedRows) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("code", domain.getCode());
        item.put("name", domain.getName());
        item.put("deletedRows", deletedRows);
        return item;
    }

    /**
     * 保护表断言（启动期 + 执行期双重校验）。
     *
     * <p>包级可见：测试可直接构造「误含保护表」的域验证其抛异常。</p>
     *
     * @param domainCode 域编码
     * @param tables     待删表清单
     * @throws IllegalStateException 清单含永久保护表（DEMO_ACCOUNT 的 users/user_role 除外）
     */
    static void assertTablesNotProtected(String domainCode, List<String> tables) {
        if (tables == null) {
            return;
        }
        for (String table : tables) {
            assertTableName(table);
            if (!PROTECTED_TABLES.contains(table)) {
                continue;
            }
            boolean demoException = PurgeDomainEnum.DEMO_ACCOUNT.getCode().equals(domainCode)
                    && ("users".equals(table) || "user_role".equals(table));
            if (!demoException) {
                throw new IllegalStateException("清理域 " + domainCode + " 包含永久保护表 " + table
                        + "，已拒绝启动/执行（账号、角色、菜单、模板、Skill、模型配置不可删除）");
            }
        }
    }

    /**
     * 断言删除目标不含平台管理员 admin。
     *
     * <p>包级可见：测试可构造含 admin 的集合验证拒绝逻辑。</p>
     *
     * @param usernames 目标账号集合
     * @throws BusinessException 含 admin 时拒绝执行
     */
    void assertNoAdminInTargets(Collection<String> usernames) {
        if (usernames == null) {
            return;
        }
        for (String username : usernames) {
            if (username != null && ADMIN_USERNAME.equalsIgnoreCase(username.trim())) {
                throw new BusinessException(400, "清除范围包含平台管理员账号 admin，已拒绝执行");
            }
        }
    }

    /** 表名合法性断言（枚举表名只允许小写字母/数字/下划线）。 */
    private static void assertTableName(String table) {
        if (table == null || !TABLE_NAME_PATTERN.matcher(table).matches()) {
            throw new IllegalStateException("非法的表名：" + table);
        }
    }
}
