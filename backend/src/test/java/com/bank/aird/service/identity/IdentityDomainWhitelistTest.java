package com.bank.aird.service.identity;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.GitIdentityConfig;
import com.bank.aird.dto.identity.IdentityConfigUpdateRequest;
import com.bank.aird.dto.identity.IdentityConfigVO;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.entity.User;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.IdentityConfigRepository;
import com.bank.aird.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>自定义邮箱后缀白名单</b>：后缀语义、归一化、fail-closed、以及「改完不重启即生效」。
 *
 * <p><b>本类守的是「运营不该为了换个后缀去改启动参数」这一条</b>。所以判据都必须落在
 * 「<b>校验器实际读到的值</b>」上，而不是落在「库里那行长什么样」——库里存了、
 * 校验器还读启动缓存，是本类最容易出现的假绿（见变异 ②）。</p>
 *
 * <p><b>为什么必须显式清理</b>：{@link GitIdentityConfig} 是进程内单例，{@link IdentityConfigService}
 * 的 {@code @PostConstruct} 只在上下文启动时跑一次。本类改它 → 同上下文的其它用例会跟着变
 * （例如 {@code RepoLeaderGitIdentityTest} 依赖 {@code abc-bank.com} 能通过）。
 * 所以 {@code @BeforeEach} 拍快照、{@code @AfterEach} 还原，并且每次都调
 * {@link IdentityConfigService#loadPersisted()} 把 {@code loadedFromDb}/{@code source} 重置成
 * 「库里没有行」的干净状态。</p>
 *
 * <p><b>类上 {@code @Transactional}</b>：服务层写的库行随事务回滚，不会把
 * {@code identity_config} 留脏给全量里后续的用例（本仓有过「测试留下配置行、后续用例读到别人的
 * 配置」的事故）。</p>
 */
@SpringBootTest
@Transactional
class IdentityDomainWhitelistTest {

    @Autowired
    private GitIdentityConfig gitIdentityConfig;
    @Autowired
    private GitIdentityValidator validator;
    @Autowired
    private IdentityConfigService identityConfigService;
    @Autowired
    private IdentityConfigRepository identityConfigRepository;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private IdGenerator idGenerator;

    /** yml 里的默认后缀（本类用它做还原，不硬编码成字面量以免两条口径漂移）。 */
    @Value("${app.git-identity.allowed-domains:abc-bank.com}")
    private String ymlDefaultDomains;

    private boolean originalEnforceDomain;
    private String originalAllowedDomains;
    private Long actorId;

    @BeforeEach
    void snapshotAndEnable() {
        originalEnforceDomain = gitIdentityConfig.isEnforceDomain();
        originalAllowedDomains = gitIdentityConfig.getAllowedDomains();
        // 域闸默认关闭（部署决策），本类测的是「开着的时候后缀怎么匹配」，所以显式打开。
        gitIdentityConfig.setEnforceDomain(true);
        gitIdentityConfig.setAllowedDomains(ymlDefaultDomains);
        // 把 loadedFromDb 重置成「库里没有行」，source 才是干净的 YML_DEFAULT 起点。
        identityConfigRepository.deleteAll();
        identityConfigService.loadPersisted();
        actorId = userRepository.save(user("白名单维护人", null, null)).getId();
    }

    @AfterEach
    void restore() {
        gitIdentityConfig.setEnforceDomain(originalEnforceDomain);
        gitIdentityConfig.setAllowedDomains(originalAllowedDomains);
        identityConfigRepository.deleteAll();
        identityConfigService.loadPersisted();
    }

    private User user(String name, String email, Boolean verified) {
        User u = new User();
        u.setId(idGenerator.nextId());
        u.setUsername("whitelist-" + idGenerator.nextId());
        u.setPasswordHash("x");
        u.setName(name);
        u.setRole("DEVELOPER");
        u.setActive(true);
        u.setGitName(name);
        u.setGitEmail(email);
        // 库里 git_email_verified 是 NOT NULL：null 会直接违反约束（并且会掩盖断言本身）
        u.setGitEmailVerified(Boolean.TRUE.equals(verified));
        u.setCreatedAt(java.time.Instant.now());
        u.setUpdatedAt(java.time.Instant.now());
        return u;
    }

    private IdentityConfigVO save(List<String> domains) {
        return identityConfigService.update(new IdentityConfigUpdateRequest(domains), actorId, "白名单维护人");
    }

    // ---------- 判据 1：后缀命中（含子域），且不是「子串」 ----------

    @Test
    void suffixEntryMatchesItselfAndSubdomainsButNotLookalikes() {
        gitIdentityConfig.setAllowedDomains("abc-bank.com");

        assertTrue(validator.isDomainAllowed("a@abc-bank.com"), "全等命中");
        assertTrue(validator.isDomainAllowed("a@mail.abc-bank.com"),
                "后缀语义：abc-bank.com 必须命中 mail.abc-bank.com（这正是「自定义后缀」的实际内容）");
        assertTrue(validator.isDomainAllowed("A@MAIL.ABC-Bank.com"), "大小写不敏感");

        assertFalse(validator.isDomainAllowed("a@notabc-bank.com"),
                "必须先有一个点：后缀不是子串，notabc-bank.com 不得命中");
        assertFalse(validator.isDomainAllowed("a@abc-bank.com.evil.example"),
                "以条目为前缀的别的域也不得命中");

        User ok = user("甲", "a@mail.abc-bank.com", true);
        assertTrue(validator.check(ok).ok(), "子域邮箱必须能通过整条校验（不只是 isDomainAllowed）");
    }

    @Test
    void foreignDomainIsRejectedWithTheAllowedSuffixesListed() {
        gitIdentityConfig.setAllowedDomains("abc-bank.com");

        User gmail = user("乙", "x@gmail.com", true);
        assertFalse(validator.check(gmail).ok(), "个人邮箱域在开关开启时必须被拒");

        User foreign = user("丙", "x@example.org", true);
        GitIdentityValidator.ValidationResult r = validator.check(foreign);
        assertFalse(r.ok());
        assertTrue(r.reason().contains("abc-bank.com"),
                "拒绝消息里必须列出允许的后缀，否则用户只能来问运维：" + r.reason());
    }

    // ---------- 判据 2：空白名单 = 谁都不许（fail-closed），并且启动/保存时 warn ----------

    @Test
    void emptyWhitelistDeniesEveryoneAndWarnsOnce() {
        Logger logger = (Logger) LoggerFactory.getLogger(IdentityConfigService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            IdentityConfigVO vo = save(List.of());

            assertTrue(vo.allowedDomains().isEmpty(), "空数组是合法保存（表示不允许任何域）");
            assertEquals(IdentityConfigService.SOURCE_DB, vo.allowedDomainsSource());
            assertTrue(vo.effectiveNote().contains("任何邮箱域都会被拒绝"),
                    "生效说明必须说清「空 = 谁都不许」，不能让人以为是全部放行：" + vo.effectiveNote());

            assertFalse(validator.isDomainAllowed("a@abc-bank.com"), "空白名单下连原后缀也不许");
            assertFalse(validator.check(user("丁", "a@abc-bank.com", true)).ok());

            assertTrue(appender.list.stream()
                            .anyMatch(e -> e.getLevel().toString().equals("WARN")
                                    && e.getFormattedMessage().contains("任何邮箱域都会被拒绝")),
                    "空白名单 + 开关开启是配置错误，必须有 log.warn 提示（否则没人会去看）");
        } finally {
            logger.detachAppender(appender);
        }
    }

    // ---------- 判据 3：@ABC-Bank.com 归一化为 abc-bank.com ----------

    @Test
    void leadingAtAndUppercaseAreNormalizedBeforeStoring() {
        IdentityConfigVO vo = save(List.of("@ABC-Bank.com", "Mail.ABC-BANK.com"));

        assertEquals(List.of("abc-bank.com", "mail.abc-bank.com"), vo.allowedDomains(),
                "入库前要归一化：去前导 @、转小写（保序、去重）");
        assertTrue(validator.isDomainAllowed("a@abc-bank.com"), "归一化后必须能通过");

        String stored = identityConfigRepository.findById(1)
                .orElseThrow(() -> new AssertionError("保存后库里必须有那一行"))
                .getAllowedDomains();
        assertEquals("abc-bank.com,mail.abc-bank.com", stored,
                "库里存的就是归一化后的串（与 yml 同格式，两边可对照）");
    }

    @Test
    void duplicateAndWhitespaceEntriesAreCollapsed() {
        IdentityConfigVO vo = save(List.of(" ABC-Bank.com ", "abc-bank.com", "@abc-bank.com"));

        assertEquals(List.of("abc-bank.com"), vo.allowedDomains(), "三种写法是同一个后缀，只留一条");
    }

    // ---------- 判据 4：改白名单不重启即生效，source 从 YML_DEFAULT 变 DB ----------

    @Test
    void savedWhitelistTakesEffectWithoutRestartAndSourceFlipsToDb() {
        // 起点：库里没有行 → 生效值来自 application.yml
        IdentityConfigVO before = identityConfigService.get();
        assertEquals(IdentityConfigService.SOURCE_YML, before.allowedDomainsSource(),
                "库里没有已保存的白名单时，来源必须如实显示为 yml 默认值");
        assertFalse(before.loadedFromDb());
        assertTrue(validator.isDomainAllowed("a@abc-bank.com"), "yml 默认值生效");

        // 运行中修改（不重启、不重建上下文）
        IdentityConfigVO after = save(List.of("newco.example"));

        assertEquals(IdentityConfigService.SOURCE_DB, after.allowedDomainsSource(),
                "保存后来源必须变成 DB（否则界面无法回答「我看到的这份是哪来的」）");
        assertTrue(after.loadedFromDb());
        assertEquals(List.of("newco.example"), after.allowedDomains());
        assertNotNull(after.updatedAt(), "保存要留时间戳");
        assertEquals(actorId, after.updatedBy(), "保存要留操作人");

        // 关键：校验器读到的已经是新值，而不是启动时的缓存
        assertTrue(validator.isDomainAllowed("a@newco.example"), "改完必须立即生效（无需重启）");
        assertFalse(validator.isDomainAllowed("a@abc-bank.com"),
                "旧后缀必须不再生效——若这里仍然通过，说明生效值来自启动缓存，本次改动等于没做");

        // 重新读一次库（模拟另一次请求）：来源仍是 DB，值仍是新的
        identityConfigService.loadPersisted();
        IdentityConfigVO reread = identityConfigService.get();
        assertEquals(IdentityConfigService.SOURCE_DB, reread.allowedDomainsSource());
        assertEquals(List.of("newco.example"), reread.allowedDomains(), "库里存住的那份也是新值");
    }

    // ---------- 非法条目：整单 400，并指出第几项 ----------

    @Test
    void invalidEntryIsRejectedWithItsIndexAndNothingIsApplied() {
        gitIdentityConfig.setAllowedDomains("abc-bank.com");

        BusinessException e = assertThrows(BusinessException.class,
                () -> save(List.of("newco.example", "bad entry.com")));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("第 2 项"),
                "必须指出第几项，否则 5 条里错 1 条只能一条条试：" + e.getMessage());

        assertEquals(List.of("abc-bank.com"), gitIdentityConfig.allowedDomainList(),
                "整单被拒时不得部分生效（否则「保存失败」却已经改了行为）");
        assertFalse(identityConfigRepository.findById(1).isPresent(), "被拒时不得写库");
    }

    @Test
    void blankEntryIsRejectedEvenThoughEmptyListIsLegal() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> save(List.of("abc-bank.com", "  ")));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("第 2 项") && e.getMessage().contains("空"),
                "空串项要说清是「第 2 项为空」：" + e.getMessage());
    }

    @Test
    void singleLabelIntranetSuffixIsAccepted() {
        IdentityConfigVO vo = save(List.of("local"));

        assertEquals(List.of("local"), vo.allowedDomains(), "单段内网后缀（如 local）允许");
        assertTrue(validator.isDomainAllowed("a@build.local"), "单段条目同样按后缀匹配");
    }

    @Test
    void missingAllowedDomainsFieldIsRejectedAs400() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> identityConfigService.update(new IdentityConfigUpdateRequest(null), actorId, "x"));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("allowedDomains"), "要说清缺的是哪个字段：" + e.getMessage());
    }

    /**
     * 试图通过本接口改开关必须 <b>400</b>，而不是「200 但开关没变」。
     *
     * <p>静默忽略这个字段的后果：调用方看到 200、以为已经开启邮箱域校验，随后在仓库列表上
     * 找不到「域不合规」的提示，最后才发现开关根本没动——比直接报错难查得多。</p>
     */
    @Test
    void switchCannotBeChangedThroughThisApi() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> identityConfigService.update(
                        new IdentityConfigUpdateRequest(List.of("abc-bank.com"), Boolean.TRUE), actorId, "x"));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("部署配置"),
                "必须说清开关归部署配置，而不是只说「不支持」：" + e.getMessage());
        assertTrue(e.getMessage().contains("app.git-identity.enforce-domain"),
                "要给出配置键名，运维才知道去哪改：" + e.getMessage());
        assertTrue(gitIdentityConfig.isEnforceDomain(), "开关不得被这次请求改动（这里仍是 @BeforeEach 打开的 true）");
        assertFalse(identityConfigRepository.findById(1).isPresent(), "被拒时不得写库");
    }

    @Test
    void noteExplainsSuffixSemanticsInOnePlace() {
        IdentityConfigVO vo = save(List.of("abc-bank.com", "mail.abc-bank.com"));

        String note = vo.effectiveNote();
        assertTrue(note.startsWith("当前生效："), "生效说明以后端为唯一文案来源：" + note);
        assertTrue(note.contains("2"), "要说清允许几条：" + note);
        assertTrue(note.toLowerCase(Locale.ROOT).contains("mail.abc-bank.com"),
                "要说明「后缀匹配」会顺带命中子域，否则运维不知道为什么多出一条：" + note);
    }

    // ---------- 审计：改配置的账要记得住，且不许把白名单串塞进阶段列 ----------

    /** 本类写下的「白名单变更」审计行（按 action 过滤，测试事务内只会有本用例写的）。 */
    private List<AuditLog> identityAudits() {
        return auditLogRepository.findAll().stream()
                .filter(a -> "IDENTITY_CONFIG_UPDATE".equals(a.getAction()))
                .toList();
    }

    /**
     * 真实故障复现：白名单拼起来 37 字符 → 曾经 500（`Value too long for column "stage_to"`）。
     *
     * <p>两条内网后缀加一个逗号就超了 `stage_from/stage_to VARCHAR(32)`，于是「改配置」这个动作
     * 被审计表的结构挡住，而报错信息与「白名单非法」毫无关系，很难自查。</p>
     */
    @Test
    void longWhitelistSavesAndAuditKeepsStageColumnsEmpty() throws Exception {
        List<String> domains = List.of("abc-bank.com", "users.noreply.github.com");
        assertEquals(37, String.join(",", domains).length(),
                "元断言：这条用例必须真的超过 32 字符，否则复现不了本次故障");

        IdentityConfigVO vo = save(domains);

        assertEquals(domains, vo.allowedDomains(), "37 字符的白名单必须存得进去（否则故障没修）");

        List<AuditLog> rows = identityAudits();
        assertEquals(1, rows.size(), "保存成功必须留一条审计");
        AuditLog row = rows.get(0);
        assertNull(row.getStageFrom(), "白名单变更不是阶段流转：stage_from 必须为空");
        assertNull(row.getStageTo(), "stage_to 是 VARCHAR(32) 的阶段名，白名单串不许塞这里");

        JsonNode detail = new ObjectMapper().readTree(row.getDetailJson());
        assertEquals("[\"abc-bank.com\",\"users.noreply.github.com\"]", detail.path("after").toString(),
                "前后值要进 detail，否则「改了哪些后缀」就查不出来了");
        assertEquals("[\"abc-bank.com\"]", detail.path("before").toString(),
                "before 取变更前的生效值（本用例起点是 yml 默认 abc-bank.com）");
        assertFalse(detail.path("enforceDomain").isMissingNode(), "detail 里要带开关生效值");
    }

    /** 没改成就不许记一条「改了」的账（审计只记结果，不记尝试）。 */
    @Test
    void rejectedSaveLeavesNoAuditRow() {
        int before = identityAudits().size();

        assertThrows(BusinessException.class, () -> save(List.of("abc-bank.com", "bad entry.com")));
        assertEquals(before, identityAudits().size(), "非法条目整单被拒：不得产生审计行");

        assertThrows(BusinessException.class, () -> identityConfigService.update(
                new IdentityConfigUpdateRequest(List.of("abc-bank.com"), Boolean.TRUE), actorId, "x"));
        assertEquals(before, identityAudits().size(), "试图改开关被 400：同样不得留痕");
    }
}
