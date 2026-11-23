package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitIdentityConfig;
import com.bank.aird.dto.identity.IdentityConfigUpdateRequest;
import com.bank.aird.dto.identity.IdentityConfigVO;
import com.bank.aird.entity.IdentityConfig;
import com.bank.aird.repository.IdentityConfigRepository;
import com.bank.aird.service.AuditLogService;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Git 邮箱<b>后缀白名单</b>的运行时配置（落库 + 立即生效）。
 *
 * <p><b>为什么不能再只靠 yml</b>：{@code app.git-identity.allowed-domains} 改一次要改部署配置 +
 * 重启，而内网的后缀是运营数据（比如新并进来一个事业部就多一个后缀）。这类数据放 yml 里，
 * 结局一定是「跑着的那份和仓里那份不一样」。</p>
 *
 * <p><b>持久化风格刻意与 {@code CodeGenConfigService} 一致</b>（本仓只留一套，不造第二套）：</p>
 * <ol>
 *   <li>{@code @PostConstruct} 先拍 yml 基线，再叠加库值；</li>
 *   <li>库里没有行 → 用 yml 默认值，{@code loadedFromDb=false}，界面据此显示「用的是默认值」；</li>
 *   <li>读不出来（行损坏 / 值非法）→ <b>不启动失败</b>，{@code log.error} + 回落 yml + {@code loadedFromDb=false}；</li>
 *   <li>保存：<b>先内存生效，再写库</b>；写库失败抛 500 并明说「本次已生效、重启会回默认」——不吞。</li>
 * </ol>
 *
 * <p><b>开关不在这里</b>：{@code app.git-identity.enforce-domain} 是部署决策，本服务只读它。
 * 界面上把「开关要改部署配置」写清楚，好过给一个点了不落库的开关。</p>
 *
 * <p><b>空白名单 + 开关开启 = 不允许任何域</b>（fail-closed）。那是配置错误而不是「全部放行」，
 * 所以启动时 {@code log.warn} 一次，别让人以为「没配就是都行」。</p>
 */
@Service
public class IdentityConfigService {

    private static final Logger log = LoggerFactory.getLogger(IdentityConfigService.class);

    /** 单行表固定主键（与 V35 的约定一致）。 */
    private static final int SINGLETON_ID = 1;

    /** 来源标识：库里的运营配置 / yml 默认值。 */
    public static final String SOURCE_DB = "DB";
    public static final String SOURCE_YML = "YML_DEFAULT";

    /** 配置键名（随 VO 返回，运维照着改）。 */
    public static final String ENFORCE_DOMAIN_KEY = "app.git-identity.enforce-domain";

    /**
     * 合法域名条目：字母/数字/连字符/点；每段不能以连字符开头或结尾。
     * 允许单段（如内网 {@code local}），但**不允许**空串、空格、下划线、{@code @}。
     */
    private static final Pattern ENTRY_PATTERN =
            Pattern.compile("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$");

    private final GitIdentityConfig gitIdentityConfig;
    private final IdentityConfigRepository repository;
    private final AuditLogService auditLogService;

    /** 本次运行是否成功从库里读到白名单（false = 用的是 yml 默认 / 读不出来）。 */
    private volatile boolean loadedFromDb = false;
    /** 库里那行的元信息（来源为 DB 时才有值）。 */
    private volatile Instant updatedAt;
    private volatile Long updatedBy;

    /** yml 基线（@PostConstruct 时拍下；用于说明「默认值是什么」）。 */
    private volatile String ymlBaselineDomains = "";

    public IdentityConfigService(GitIdentityConfig gitIdentityConfig,
                                 IdentityConfigRepository repository,
                                 AuditLogService auditLogService) {
        this.gitIdentityConfig = gitIdentityConfig;
        this.repository = repository;
        this.auditLogService = auditLogService;
    }

    /** 启动装载：先记 yml 基线，再叠加库值。 */
    @PostConstruct
    public void init() {
        ymlBaselineDomains = gitIdentityConfig.getAllowedDomains();
        loadPersisted();
    }

    /**
     * 从库中重新载入白名单（覆盖到 {@link GitIdentityConfig}，因此立即对校验生效）。
     *
     * <p>任何失败都不抛：库里的脏值/坏行不该让服务起不来——那会把「配置读不出来」升级成
     * 「服务起不来」。读不出来时回落 yml 并把 {@code loadedFromDb} 置 false，界面会显示出来。</p>
     */
    public void loadPersisted() {
        try {
            Optional<IdentityConfig> row = repository.findById(SINGLETON_ID);
            if (row.isEmpty()) {
                loadedFromDb = false;
                updatedAt = null;
                updatedBy = null;
                log.info("identity_config 无已保存行：邮箱后缀白名单使用 application.yml 默认值（{}）",
                        join(gitIdentityConfig.allowedDomainList()));
            } else {
                IdentityConfig saved = row.get();
                List<String> fromDb = parseStoredDomains(saved.getAllowedDomains());
                applyAllowedDomains(fromDb);
                loadedFromDb = true;
                updatedAt = saved.getUpdatedAt();
                updatedBy = saved.getUpdatedBy();
                log.info("已从 identity_config 载入邮箱后缀白名单（{} 条，updatedAt={}, updatedBy={}）",
                        fromDb.size(), saved.getUpdatedAt(), saved.getUpdatedBy());
            }
        } catch (Exception e) {
            loadedFromDb = false;
            log.error("读取已保存的邮箱后缀白名单失败，本次运行回落到 application.yml 默认值"
                    + "（界面会显示 loadedFromDb=false）：{}", e.getMessage(), e);
        }
        warnIfEnabledButEmpty();
    }

    /** 当前生效配置（含来源与时间戳）。 */
    public IdentityConfigVO get() {
        List<String> domains = gitIdentityConfig.allowedDomainList();
        boolean enforce = gitIdentityConfig.isEnforceDomain();
        String source = loadedFromDb ? SOURCE_DB : SOURCE_YML;
        return new IdentityConfigVO(
                enforce,
                ENFORCE_DOMAIN_KEY,
                domains,
                source,
                loadedFromDb ? "库中配置（界面保存，立即生效）"
                        : "application.yml 默认值（库里没有已保存的白名单，或上次保存的读不出来）",
                loadedFromDb,
                updatedAt,
                updatedBy,
                note(enforce, domains.size()));
    }

    /**
     * 保存后缀白名单：<b>先内存生效 → 再写库</b>。
     *
     * <p>顺序与 {@code CodeGenConfigService} 保持一致：内存先生效，用户当场就能用；写库失败再报 500，
     * 并且必须把「本次已生效、重启会回默认」说清楚——两者对运维的动作完全不同。</p>
     *
     * <p><b>事务边界（如实说明，不吞异常）</b>：写库与写审计在同一个 {@code @Transactional} 里。
     * 若<b>审计</b>写失败，白名单那一行会随事务回滚，但<b>内存里的新值不会回退</b>（内存不是事务资源）
     * ——即「校验与界面已是新值、库里仍是旧值」，重启或下次保存成功后自愈。这里<b>不 catch 审计异常</b>：
     * 配置变更必须留痕，吞掉审计失败比报错更糟（那会变成「改了但查不到谁改的」）。</p>
     *
     * @param req       请求（{@code allowedDomains} 可为空数组，表示「开启时不允许任何域」；
     *                  若显式带了 {@code enforceDomain}，本方法整单 400——开关不接受接口修改）
     * @param actorId   操作人（留痕）
     * @param actorName 操作人名称（可空）
     * @return 保存后的生效配置
     */
    @Transactional
    public IdentityConfigVO update(IdentityConfigUpdateRequest req, Long actorId, String actorName) {
        if (req == null || req.allowedDomains() == null) {
            throw new BusinessException(400, "请求体缺少 allowedDomains（空数组表示不配置任何后缀）");
        }
        // 试图通过接口改开关：明确拒绝，而不是「200 + 开关没变」（那会让人以为已经开了）
        if (req.enforceDomain() != null) {
            throw new BusinessException(400, "开关 " + ENFORCE_DOMAIN_KEY + " 属部署配置，不能通过本接口修改"
                    + "（当前生效值：" + gitIdentityConfig.isEnforceDomain() + "）。"
                    + "如需启用/停用邮箱后缀校验，请改部署配置并重启；本接口只保存后缀白名单，保存后立即生效。");
        }
        List<String> normalized = normalizeEntries(req.allowedDomains());
        List<String> beforeList = gitIdentityConfig.allowedDomainList();

        // 1) 内存生效（立即对校验与界面生效）
        applyAllowedDomains(normalized);
        warnIfEnabledButEmpty();

        // 2) 写库
        try {
            IdentityConfig row = repository.findById(SINGLETON_ID).orElseGet(IdentityConfig::new);
            row.setId(SINGLETON_ID);
            row.setAllowedDomains(join(normalized));
            row.setUpdatedAt(Instant.now());
            row.setUpdatedBy(actorId);
            repository.save(row);
            loadedFromDb = true;
            updatedAt = row.getUpdatedAt();
            updatedBy = actorId;
        } catch (RuntimeException e) {
            log.error("邮箱后缀白名单落库失败：{}", e.getMessage(), e);
            throw new BusinessException(500, "Git 邮箱后缀白名单本次已生效、重启会回默认：写库失败（"
                    + e.getMessage() + "）。请检查数据库可用性后重试保存。");
        }

        // 3) 留痕：stageFrom/stageTo 必须为 null。
        //    这两列是 VARCHAR(32) 的「阶段名」语义（枚举名或 null）。曾经把白名单拼串当阶段名传进去，
        //    两个内网后缀加一个逗号就 37 字符 —— **改配置这个动作本身被审计表的结构挡住了**，
        //    报的是 `Value too long for column "stage_to"`，与「白名单非法」毫无关系，极难自查。
        //    白名单的前后值属于 detail 的内容，不是阶段流转。
        auditLogService.log(null, actorId, actorName, "IDENTITY_CONFIG_UPDATE", null, null,
                auditDetail(beforeList, normalized));
        return get();
    }

    /**
     * 审计明细：前后两份后缀列表 + 开关生效值（前后值放 detail，不放 stageFrom/stageTo）。
     *
     * @param before 变更前的后缀列表（取内存里的生效值）
     * @param after  变更后的后缀列表（已归一化）
     * @return 可序列化的明细（用 LinkedHashMap 保序，日志里读起来和请求顺序一致）
     */
    private Map<String, Object> auditDetail(List<String> before, List<String> after) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("before", before);
        detail.put("after", after);
        detail.put("enforceDomain", gitIdentityConfig.isEnforceDomain());
        detail.put("source", SOURCE_DB);
        return detail;
    }

    // ---------- 内部 ----------

    /** 覆盖到配置对象（校验器与界面都读它，所以改完立即生效，无需重启）。 */
    private void applyAllowedDomains(List<String> domains) {
        gitIdentityConfig.setAllowedDomains(join(domains));
    }

    /** 开启却没有任何后缀 → 一律拒绝（fail-closed），启动/保存时各提醒一次。 */
    private void warnIfEnabledButEmpty() {
        if (gitIdentityConfig.isEnforceDomain() && gitIdentityConfig.allowedDomainList().isEmpty()) {
            log.warn("已启用邮箱后缀校验（{} = true）但后缀白名单为空：任何邮箱域都会被拒绝"
                    + "（这是配置错误，不是「全部放行」）。请在「系统管理 → 代码生成配置 → Git 邮箱校验」补上内网后缀。",
                    ENFORCE_DOMAIN_KEY);
        }
    }

    /**
     * 归一化并校验条目：去空白、去前导 {@code @}、转小写、去重；非法项整单 400 并指出第几项。
     *
     * <p>为什么不「静默丢弃非法项」：静默丢弃会让人以为存了 3 条、实际只有 2 条，
     * 然后去查「为什么 a@x.com 还是被拒」。宁可整单拒绝并告诉他是第几项。</p>
     *
     * @param raw 原始条目
     * @return 归一化后的条目（保序、去重）
     */
    static List<String> normalizeEntries(List<String> raw) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            String original = raw.get(i) == null ? "" : raw.get(i).trim();
            String value = original.startsWith("@") ? original.substring(1) : original;
            value = value.trim().toLowerCase(Locale.ROOT);
            if (value.isEmpty()) {
                throw new BusinessException(400, "第 " + (i + 1) + " 项为空：每个条目都必须是一个邮箱后缀（如 abc-bank.com）");
            }
            if (!ENTRY_PATTERN.matcher(value).matches()) {
                throw new BusinessException(400, "第 " + (i + 1) + " 项不是合法域名：「" + raw.get(i)
                        + "」（只允许字母/数字/连字符/点，不能有空格或多余 @）");
            }
            if (!out.contains(value)) {
                out.add(value);
            }
        }
        return out;
    }

    /**
     * 解析库里存的那串（容错：脏值跳过并 log.error，不炸启动）。
     *
     * @param stored 逗号分隔的条目
     * @return 能用的条目（保序、去重）
     */
    private List<String> parseStoredDomains(String stored) {
        List<String> out = new ArrayList<>();
        if (stored == null || stored.isBlank()) {
            return out;
        }
        int dropped = 0;
        for (String part : stored.split(",")) {
            String value = part.trim().toLowerCase(Locale.ROOT);
            if (value.startsWith("@")) {
                value = value.substring(1);
            }
            if (value.isEmpty()) {
                continue;
            }
            if (!ENTRY_PATTERN.matcher(value).matches()) {
                dropped++;
                continue;
            }
            if (!out.contains(value)) {
                out.add(value);
            }
        }
        if (dropped > 0) {
            log.error("identity_config.allowed_domains 中含 {} 个非法条目，已跳过（其余照常生效）。"
                    + "请到「系统管理 → 代码生成配置 → Git 邮箱校验」重新保存一份干净的白名单", dropped);
        }
        return out;
    }

    private String join(List<String> domains) {
        return domains == null ? "" : String.join(",", domains);
    }

    /** 一句话说明当前生效语义（唯一文案来源，前端不自造）。 */
    private String note(boolean enforce, int count) {
        if (!enforce) {
            return "当前生效：未启用，不校验邮箱域（gitEmail 仍必填、仍全局唯一）。"
                    + "启用需改部署配置 " + ENFORCE_DOMAIN_KEY + "=true 并重启。"
                    + "注意：这不改变「提交身份是作者自述（A1）」——平台从不验证提交人是谁";
        }
        if (count == 0) {
            return "当前生效：已启用，但后缀白名单为空——任何邮箱域都会被拒绝（配置错误，不是全部放行）";
        }
        return "当前生效：已启用，允许后缀 " + count + " 条（后缀匹配：abc-bank.com 也命中 mail.abc-bank.com）";
    }

    /** 测试与排障用：yml 基线（不含库值）。 */
    public String ymlBaselineDomains() {
        return ymlBaselineDomains;
    }
}
