package com.bank.aird.init;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.*;
import com.bank.aird.enums.*;
import com.bank.aird.repository.*;
import com.bank.aird.service.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 演示数据初始化：
 * <ul>
 *   <li><b>每次启动都执行（幂等）</b>：5 个演示用户的 Git 身份补齐（见
 *       {@link #seedDemoUserGitIdentitiesIfAbsent()}，只补空值）+ 3 个演示仓库 + ④ 及之前
 *       演示需求的 ReqRepoLink 补齐（见 {@link #seedDemoReposIfAbsent()}）。存量库升级也必须
 *       有仓库可选、能过 ④ 门禁，且 ⑤ 的提交身份不能三级全空。</li>
 *   <li><b>仅库为空时执行一次</b>：5 角色用户 / 2 需求计划 / 10 条需求覆盖各阶段 / 迭代与 Backlog /
 *       投产双状态 / 阻断示例 / 里程碑预警 / 内置 11 阶段 Skill / 默认模板 / Mock 模型配置。</li>
 * </ul>
 */
@Component
public class DataInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);

    private final UserRepository userRepository;
    private final UserRoleRepository userRoleRepository;
    private final RequirementPlanRepository planRepository;
    private final RequirementRepository requirementRepository;
    private final FeatureRepository featureRepository;
    private final UserStoryRepository userStoryRepository;
    private final AcceptanceCriteriaRepository acRepository;
    private final SprintRepository sprintRepository;
    private final StorySprintHistoryRepository historyRepository;
    private final FeaturePhaseRecordRepository phaseRecordRepository;
    private final ReleasePlanRepository releasePlanRepository;
    private final ReleaseItemRepository releaseItemRepository;
    private final ReviewRecordRepository reviewRecordRepository;
    private final SpecDocumentRepository specDocumentRepository;
    private final TestReportRepository testReportRepository;
    private final ArtifactResultRepository artifactResultRepository;
    private final StageBlockRecordRepository blockRecordRepository;
    private final StageApprovalRepository stageApprovalRepository;
    private final SkillRepository skillRepository;
    private final SkillVersionRepository skillVersionRepository;
    private final TemplateRepository templateRepository;
    private final ModelConfigRepository modelConfigRepository;
    private final RepoRepository repoRepository;
    private final ReqRepoLinkRepository reqRepoLinkRepository;
    private final AppMetaRepository appMetaRepository;
    private final PasswordEncoder passwordEncoder;
    private final IdGenerator idGenerator;
    private final CodeGenerator codeGenerator;
    private final MockAiService mockAiService;
    private final SpecDocService specDocService;
    private final UserStoryService userStoryService;
    private final ArtifactResultService artifactResultService;
    private final com.bank.aird.config.StorageService storageService;

    @Value("${app.demo.seed-enabled:true}")
    private boolean seedEnabled;

    /**
     * 演示计划编码（存量库补齐的取值范围：只处理演示计划下的需求，避免污染真实需求）。
     */
    private static final List<String> DEMO_PLAN_CODES = List.of("PLAN2026001", "PLAN2026002");

    /**
     * 5 个演示账号（存量库幂等补齐 Git 身份时<b>只</b>处理这些账号）。
     *
     * <p>真实用户的 Git 身份是「上线前必配项」，必须由人在「用户与权限」维护，演示数据不得代填。</p>
     */
    private static final List<String> DEMO_USERNAMES = List.of("admin", "reqm", "dev", "qa", "biz");

    /**
     * 演示 Git 邮箱域：必须落在 {@code app.git-identity.allowed-domains} 白名单内
     * （默认 {@code abc-bank.com}，见 com.bank.aird.config.GitIdentityConfig）。
     *
     * <p>为什么不用登录邮箱域 {@code @bank.demo}：那是 {@code User.email} 的演示域，<b>不在</b>
     * Git 邮箱域白名单里；若拿它当 {@code gitEmail}，提交身份预览会永远停在
     * 「邮箱域不在白名单：bank.demo」——演示数据等于没配，反而把缺陷 A 换个文案再报一次。</p>
     */
    private static final String DEMO_GIT_EMAIL_DOMAIN = "abc-bank.com";

    /**
     * 「④ 及之前（含 ④ 待确认）」的需求状态集合：{@code stageOrder() <= 4} 且非终态
     * （{@code BLOCKED}/{@code TERMINATED} 的 stageOrder 为 null，天然被排除；
     * {@code REPORT_*}/{@code COMPLETED} 的 stageOrder 为 8，同样被排除）。
     *
     * <p>即 PENDING_REVIEW / SUPPLEMENTING / REVIEWED / SPEC_GENERATING / SPEC_PENDING_REVIEW /
     * SPEC_APPROVED / FEATURE_STORY_GENERATING / FEATURE_STORY_PENDING_CONFIRM。</p>
     */
    private static final List<RequirementStatus> PRE_FEATURE_CONFIRM_STATUSES =
            java.util.Arrays.stream(RequirementStatus.values())
                    .filter(s -> s.stageOrder() != null && s.stageOrder() <= 4 && !s.isTerminal())
                    .toList();

    /**
     * 历史演示需求 code → 演示仓库业务键（<b>唯一</b>匹配依据）。
     *
     * <p>本表只覆盖 4 条<b>预置</b>历史演示需求的固定编号，用于「标题被改过但编号未变」的存量库。
     * 匹配一律走 {@link #demoRepoKeysOf(Requirement)} 的编号精确比对，<b>不做任何标题语义推测</b>：
     * 补链的唯一正当目的是让预置演示需求在 ④ 门禁上线后仍能继续推进，而不是让演示计划下
     * 新建的需求免检。</p>
     */
    private static final Map<String, List<String>> DEMO_REQ_FILE_REPOS = Map.of(
            "REQ-PLAN2026001-001", List.of("mb-app", "core-account-backend"),
            "REQ-PLAN2026001-002", List.of("credit-loan-backend"),
            "REQ-PLAN2026002-001", List.of("core-account-backend"),
            "REQ-PLAN2026001-003", List.of("mb-app", "credit-loan-backend"));

    public DataInitializer(UserRepository userRepository, UserRoleRepository userRoleRepository,
                           RequirementPlanRepository planRepository,
                           RequirementRepository requirementRepository,
                           FeatureRepository featureRepository,
                           UserStoryRepository userStoryRepository,
                           AcceptanceCriteriaRepository acRepository,
                           SprintRepository sprintRepository,
                           StorySprintHistoryRepository historyRepository,
                           FeaturePhaseRecordRepository phaseRecordRepository,
                           ReleasePlanRepository releasePlanRepository,
                           ReleaseItemRepository releaseItemRepository,
                           ReviewRecordRepository reviewRecordRepository,
                           SpecDocumentRepository specDocumentRepository,
                           TestReportRepository testReportRepository,
                           ArtifactResultRepository artifactResultRepository,
                           StageBlockRecordRepository blockRecordRepository,
                           StageApprovalRepository stageApprovalRepository,
                           SkillRepository skillRepository,
                           SkillVersionRepository skillVersionRepository,
                           TemplateRepository templateRepository,
                           ModelConfigRepository modelConfigRepository,
                           RepoRepository repoRepository,
                           ReqRepoLinkRepository reqRepoLinkRepository,
                           AppMetaRepository appMetaRepository,
                           PasswordEncoder passwordEncoder,
                           IdGenerator idGenerator,
                           CodeGenerator codeGenerator,
                           MockAiService mockAiService,
                           SpecDocService specDocService,
                           UserStoryService userStoryService,
                           ArtifactResultService artifactResultService,
                           com.bank.aird.config.StorageService storageService) {
        this.userRepository = userRepository;
        this.userRoleRepository = userRoleRepository;
        this.planRepository = planRepository;
        this.requirementRepository = requirementRepository;
        this.featureRepository = featureRepository;
        this.userStoryRepository = userStoryRepository;
        this.acRepository = acRepository;
        this.sprintRepository = sprintRepository;
        this.historyRepository = historyRepository;
        this.phaseRecordRepository = phaseRecordRepository;
        this.releasePlanRepository = releasePlanRepository;
        this.releaseItemRepository = releaseItemRepository;
        this.reviewRecordRepository = reviewRecordRepository;
        this.specDocumentRepository = specDocumentRepository;
        this.testReportRepository = testReportRepository;
        this.artifactResultRepository = artifactResultRepository;
        this.blockRecordRepository = blockRecordRepository;
        this.stageApprovalRepository = stageApprovalRepository;
        this.skillRepository = skillRepository;
        this.skillVersionRepository = skillVersionRepository;
        this.templateRepository = templateRepository;
        this.modelConfigRepository = modelConfigRepository;
        this.repoRepository = repoRepository;
        this.reqRepoLinkRepository = reqRepoLinkRepository;
        this.appMetaRepository = appMetaRepository;
        this.passwordEncoder = passwordEncoder;
        this.idGenerator = idGenerator;
        this.codeGenerator = codeGenerator;
        this.mockAiService = mockAiService;
        this.specDocService = specDocService;
        this.userStoryService = userStoryService;
        this.artifactResultService = artifactResultService;
        this.storageService = storageService;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        // 管理员已执行过数据清除：禁止再自动播种演示数据（DB 标记优先于配置开关，因为改配置要重启而标记立即生效）
        // 必须放在所有播种逻辑（含下方的存量库幂等补齐）之前，否则清库重启后仓库/需求关联会重新长回来。
        if (appMetaRepository.findByMetaKey(DataPurgeService.SEED_DISABLED_KEY)
                .map(m -> "true".equalsIgnoreCase(m.getMetaValue())).orElse(false)) {
            log.info("检测到 demo.seed.disabled=true，跳过演示数据播种（管理员已执行数据清除）");
            return;
        }
        if (!seedEnabled) {
            return;
        }
        // ---------- 存量库幂等补齐（每次启动执行，必须在下面的提前返回之前） ----------
        // 缺陷 A（数据层）：5 个演示用户预置 Git 身份（gitName/gitEmail）。
        // 同样必须在 userRepository.count() 提前返回之前：线上 H2 file 模式部署时库中已有 users，
        // 若只写在「空库分支」里，存量库的演示用户永远补不上 gitName/gitEmail，
        // ⑤ 的提交身份三级取值就一直是空的。
        seedDemoUserGitIdentitiesIfAbsent();
        // 为什么必须在 userRepository.count() 之前：线上以 H2 file 模式部署时库中已有 users，
        // 若补齐逻辑留在「空库分支」里，升级后 repo 表仍为空 →「仓库与交付设定 → 涉及仓库」
        // 下拉无值、④ 确认被新门禁拦成 409 → 用户被彻底卡死。
        seedDemoReposIfAbsent();
        if (userRepository.count() > 0) {
            return;
        }
        log.info("========== 初始化演示数据 ==========");
        User admin = user("admin", "安平台", "PLATFORM_ADMIN", "平台运营部", 1L);
        User reqm = user("reqm", "许清楚", "REQ_MANAGER", "需求管理部", 2L);
        User dev = user("dev", "张开发", "DEVELOPER", "研发中心", 3L);
        User qa = user("qa", "王测试", "QA", "测试中心", 4L);
        User biz = user("biz", "李业务", "BUSINESS_OWNER", "个人金融部", 5L);

        RequirementPlan plan1 = plan("PLAN2026001", "2026 个人金融第一批需求计划", 2026, reqm);
        RequirementPlan plan2 = plan("PLAN2026002", "2026 对公业务第一批需求计划", 2026, reqm);

        // ---------- 演示仓库（⑤ 涉及仓库前置门禁的数据基础） ----------
        // 门禁上线后：「关联仓库」下拉必须有可选仓库，否则试用者无法推进 ④ → ⑤。
        // 幂等：repo_key 已存在则跳过（本方法仅在库为空时执行，双保险）。
        java.util.Map<String, Repo> demoRepos = seedDemoRepos(dev);

        LocalDate today = LocalDate.now();
        // R1 卡点①（里程碑预警：计划开发 3 天后）
        Requirement r1 = requirement("个人手机银行转账限额管理优化", plan1, biz,
                RequirementStatus.PENDING_REVIEW, today.plusDays(3), today.plusDays(30), today.plusDays(60));
        reviewOf(r1);
        // R2 打回补充材料（里程碑预警：1 天后）
        Requirement r2 = requirement("信用卡分期提前还款流程优化", plan1, biz,
                RequirementStatus.SUPPLEMENTING, today.plusDays(1), today.plusDays(25), today.plusDays(55));
        reviewOf(r2);
        approval(r2, MergedStageEnum.REQUIREMENT_REVIEW, StageAction.REJECT, reqm, "异常分支未定义，请补充材料");
        // R3 卡点③（需规待评审）
        Requirement r3 = requirement("企业对公账户线上开户流程", plan2, biz,
                RequirementStatus.SPEC_PENDING_REVIEW, today.plusDays(10), today.plusDays(40), today.plusDays(70));
        reviewOf(r3);
        approval(r3, MergedStageEnum.REQUIREMENT_REVIEW, StageAction.APPROVE, reqm, "评审通过");
        specOf(r3);
        // R4 卡点④（特性故事待确认）
        Requirement r4 = requirement("个人理财产品线上申购", plan1, biz,
                RequirementStatus.FEATURE_STORY_PENDING_CONFIRM, today.plusDays(6), today.plusDays(28), today.plusDays(58));
        reviewOf(r4);
        approval(r4, MergedStageEnum.REQUIREMENT_REVIEW, StageAction.APPROVE, reqm, "评审通过");
        specOf(r4);
        approval(r4, MergedStageEnum.SPEC_REVIEW, StageAction.APPROVE, dev, "需规内容完整，确认通过");
        seedFeaturesStories(r4, dev, reqm, false);
        // ④ 前置门禁的老数据补链：r1~r4 处于「④ 之前」或「④ 待确认」，补 ReqRepoLink（source=MANUAL，
        // reason=演示数据）后仍可沿流程推进；r5 已过 ④（阻断在 ⑥）、r6 在 ⑧、r7~r10 已完成，
        // 均<b>不补</b>，避免污染历史数据。r9/r10 已归档，同样不补。
        seedDemoRepoLinks(demoRepos, reqm, r1, r2, r3, r4);
        // R5 阻断示例（⑥ 单测 2 轮重试后阻断，里程碑预警）
        Requirement r5 = requirement("小微企业贷款线上审批", plan2, biz,
                RequirementStatus.BLOCKED, today.plusDays(2), today.plusDays(26), today.plusDays(56));
        r5.setAutoloopMaxRetry(2);
        requirementRepository.save(r5);
        reviewOf(r5);
        specOf(r5);
        List<UserStory> r5Stories = seedFeaturesStories(r5, dev, reqm, false);
        approval(r5, MergedStageEnum.REQUIREMENT_REVIEW, StageAction.APPROVE, reqm, "评审通过");
        approval(r5, MergedStageEnum.SPEC_REVIEW, StageAction.APPROVE, dev, "确认需规");
        approval(r5, MergedStageEnum.FEATURE_STORY, StageAction.APPROVE, reqm, "确认特性与故事");
        // ⑤ 全部通过；⑥ 首个故事强制阻断（2 轮重试仍不通过）
        for (UserStory s : r5Stories) {
            artifactResultService.upsertAll(r5.getId(), MergedStageEnum.CODE_GEN_REVIEW, s.getId(),
                    mockAiService.generateFileResults(r5, s, MergedStageEnum.CODE_GEN_REVIEW, 2, false), 2);
        }
        for (int i = 0; i < r5Stories.size(); i++) {
            UserStory s = r5Stories.get(i);
            artifactResultService.upsertAll(r5.getId(), MergedStageEnum.UNIT_TEST_VERIFY, s.getId(),
                    mockAiService.generateFileResults(r5, s, MergedStageEnum.UNIT_TEST_VERIFY, 2, i == 0), 2);
        }
        blockRecord(r5, MergedStageEnum.UNIT_TEST_VERIFY,
                "单测生成+验证第 3 轮仍未通过：" + r5Stories.get(0).getCode()
                        + " 行覆盖率 82.0% < 90%，分支覆盖率 90.0% < 100%", 2, 2);
        // R6 卡点⑧（测试报告待确认；里程碑预警：提测 3 天后）
        Requirement r6 = requirement("个人养老金账户开户", plan1, biz,
                RequirementStatus.REPORT_PENDING_CONFIRM, today.minusDays(5), today.plusDays(3), today.plusDays(33));
        reviewOf(r6);
        specOf(r6);
        List<UserStory> r6Stories = seedFeaturesStories(r6, dev, reqm, true);
        approval(r6, MergedStageEnum.REQUIREMENT_REVIEW, StageAction.APPROVE, reqm, "评审通过");
        approval(r6, MergedStageEnum.SPEC_REVIEW, StageAction.APPROVE, dev, "确认需规");
        approval(r6, MergedStageEnum.FEATURE_STORY, StageAction.APPROVE, reqm, "确认特性与故事");
        passAllAutoLoopStages(r6, r6Stories);
        testReportOf(r6);
        // R7 已完成（投产 dev 版数据源 + 迭代故事）；标题含「支付」主题词，供 P1-7 第 4 主题验收
        Requirement r7 = requirement("手机银行支付消息推送中心", plan1, biz,
                RequirementStatus.COMPLETED, today.minusDays(30), today.minusDays(10), today.plusDays(20));
        reviewOf(r7);
        specOf(r7);
        List<UserStory> r7Stories = seedFeaturesStories(r7, dev, reqm, true);
        fullApprovals(r7, reqm, dev);
        passAllAutoLoopStages(r7, r7Stories);
        testReportOf(r7);
        // R8 已完成（投产 business 版数据源 + Backlog）
        Requirement r8 = requirement("对公跨境汇款合规校验", plan2, biz,
                RequirementStatus.COMPLETED, today.minusDays(40), today.minusDays(15), today.plusDays(15));
        reviewOf(r8);
        specOf(r8);
        List<UserStory> r8Stories = seedFeaturesStories(r8, dev, reqm, true);
        fullApprovals(r8, reqm, dev);
        passAllAutoLoopStages(r8, r8Stories);
        testReportOf(r8);
        // R9/R10 已归档
        Requirement r9 = requirement("ATM 无卡取款功能", plan1, biz,
                RequirementStatus.COMPLETED, today.minusDays(90), today.minusDays(60), today.minusDays(30));
        r9.setArchived(true);
        requirementRepository.save(r9);
        reviewOf(r9);
        Requirement r10 = requirement("网点排队预约服务", plan2, biz,
                RequirementStatus.COMPLETED, today.minusDays(100), today.minusDays(70), today.minusDays(40));
        r10.setArchived(true);
        requirementRepository.save(r10);
        reviewOf(r10);

        // ---------- 迭代 ----------
        Sprint sprint1 = sprint("SPR-2026-01", "2026 年 1 月迭代", today.minusDays(10),
                today.plusDays(11), SprintStatus.IN_PROGRESS);
        Sprint sprint2 = sprint("SPR-2026-02", "2026 年 2 月迭代", today.plusDays(14),
                today.plusDays(35), SprintStatus.NOT_STARTED);
        // R7 部分故事入迭代 1，一个入迭代 2（含迁移留痕），其余 R8 故事留 Backlog
        assign(r7Stories.get(0), sprint1, reqm, "计划会拉入");
        assign(r7Stories.get(1), sprint1, reqm, "计划会拉入");
        assign(r7Stories.get(2), sprint1, reqm, "计划会拉入");
        UserStory migrated = r7Stories.get(3);
        assign(migrated, sprint2, reqm, "迭代容量不足，迁移至下一迭代");
        history(migrated, sprint1.getId(), sprint2.getId(), reqm, "迭代容量不足，迁移至下一迭代");

        // ---------- 投产计划（双版本演示） ----------
        ReleasePlan rp1 = releasePlan("2026 年 3 月投产计划", today.plusDays(45), ReleaseStatus.DRAFT, reqm);
        addRequirementItems(rp1, r7);
        ReleasePlan rp2 = releasePlan("2026 年 1 月投产计划", today.plusDays(10), ReleaseStatus.CONFIRMED, reqm);
        addRequirementItems(rp2, r8);

        // ---------- Skill / 模板 / 模型配置 ----------
        seedSkills(admin);
        seedTemplates(admin);
        seedModelConfig();

        log.info("========== 演示数据初始化完成（admin/reqm/dev/qa/biz，密码均为 123456） ==========");
    }

    // ---------- 基础对象构造 ----------

    /**
     * 演示用户 Git 身份幂等补齐（缺陷 A 数据层的存量库兜底）。
     *
     * <p><b>背景</b>：{@code User.gitName}/{@code User.gitEmail} 是提交身份三级取值
     * （故事级 → 仓库级 → 需求级）的最终落点；5 个演示用户原先都没配，导致 ⑤ 的提交身份
     * 解析三级皆空、预览永远「解析失败」。真实产品里这是上线前必配项，演示数据应预置。</p>
     *
     * <p><b>幂等口径</b>：只补空值，<b>已有值一律不覆盖</b>（尊重人在「用户与权限」里维护过的身份）；
     * 只处理 {@link #DEMO_USERNAMES} 中的 5 个演示账号，不动真实用户；
     * {@code gitEmail} 有全局唯一约束，若目标邮箱已被其他用户占用则跳过并告警（绝不因补齐导致启动失败）。</p>
     *
     * <p>{@code gitEmailVerified} 仅在<b>本次填入了 gitEmail</b> 时一并置 true：填的域恒在白名单内，
     * 与 {@code UserGitIdentityService.update} 的口径一致（域校验通过 → 置 verified）。
     * 若库中已有 gitEmail 但 verified=false，则不代改——那是一次未完成的人工校验，不能由种子数据伪造。</p>
     *
     * <p>调用位置：{@link #run(ApplicationArguments)} 中 {@code userRepository.count() > 0}
     * 提前返回<b>之前</b>，保证存量库升级后同样生效。</p>
     */
    private void seedDemoUserGitIdentitiesIfAbsent() {
        // 先在内存里收敛「已被占用的 gitEmail（小写归一）」，避免逐个失败触发唯一键异常
        java.util.Set<String> usedEmails = new java.util.HashSet<>();
        for (User u : userRepository.findAll()) {
            String e = u.getGitEmail();
            if (!isBlank(e)) {
                usedEmails.add(e.trim().toLowerCase(java.util.Locale.ROOT));
            }
        }
        int filledUsers = 0;
        for (String username : DEMO_USERNAMES) {
            User user = userRepository.findByUsername(username).orElse(null);
            if (user == null) {
                // 空库或真实库里没有该演示账号：交给空库分支按 user(...) 创建，这里跳过
                continue;
            }
            boolean changed = false;
            if (isBlank(user.getGitName())) {
                // gitName 用中文姓名（User.name），不是账号名
                user.setGitName(isBlank(user.getName()) ? username : user.getName());
                changed = true;
            }
            if (isBlank(user.getGitEmail())) {
                String candidate = username + "@" + DEMO_GIT_EMAIL_DOMAIN;
                String normalized = candidate.toLowerCase(java.util.Locale.ROOT);
                if (usedEmails.contains(normalized)) {
                    log.warn("演示用户 Git 邮箱补齐跳过：{} 已被其他用户占用（gitEmail 全局唯一）", candidate);
                } else {
                    user.setGitEmail(candidate);
                    // 域恒在白名单内 → 与「域校验通过即置 verified」的既有口径一致
                    user.setGitEmailVerified(true);
                    usedEmails.add(normalized);
                    changed = true;
                }
            }
            if (!changed) {
                continue;
            }
            user.setUpdatedAt(Instant.now());
            userRepository.save(user);
            filledUsers++;
            log.info("演示用户 Git 身份补齐：{} → gitName={} gitEmail={}",
                    username, user.getGitName(), user.getGitEmail());
        }
        if (filledUsers > 0) {
            log.info("存量库幂等补齐完成：演示用户 Git 身份本次补齐 {} 个（仅补空值，已有值不覆盖）", filledUsers);
        }
    }

    /** 空/空白判定（null 安全）。 */
    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /**
     * 演示仓库（3 个，覆盖前端 / 后端两类）—— 供「仓库与交付设定 → 涉及仓库」下拉选择。
     *
     * <p>幂等：以 {@code repo_key} 为准，已存在则复用不重复插入。字段按 {@link Repo} 实体真实定义填写
     * （实体无 code/git_url 字段：业务唯一键为 {@code repoKey}、Git 地址为 {@code gitlabUrl}）。</p>
     *
     * @return repoKey → Repo 映射（供后续补 ReqRepoLink 使用）
     */
    private java.util.Map<String, Repo> seedDemoRepos(User owner) {
        record RepoDef(String repoKey, String name, RepoType type, String gitlabUrl,
                       String techStack, String responsibility) {
        }
        List<RepoDef> defs = List.of(
                new RepoDef("mb-app", "手机银行 App（移动端）", RepoType.FRONTEND,
                        "http://gitlab.demo.local/mobile/mb-app.git",
                        "React18/TypeScript/AntD5",
                        "手机银行 App 客户端：转账、理财申购、账户查询等移动端页面与交互"),
                new RepoDef("core-account-backend", "核心账户服务（后端）", RepoType.BACKEND,
                        "http://gitlab.demo.local/core/core-account-backend.git",
                        "Java17/SpringBoot3/MySQL",
                        "账户核心服务：个人/对公开户、转账记账、限额管理与对账"),
                new RepoDef("credit-loan-backend", "信贷与理财服务（后端）", RepoType.BACKEND,
                        "http://gitlab.demo.local/loan/credit-loan-backend.git",
                        "Java17/SpringBoot3/MySQL/Kafka",
                        "信用卡分期提前还款、小微企业贷款审批、理财产品申购与赎回"));
        java.util.Map<String, Repo> repos = new java.util.LinkedHashMap<>();
        for (RepoDef def : defs) {
            Repo repo = repoRepository.findByRepoKey(def.repoKey()).orElse(null);
            if (repo == null) {
                repo = new Repo();
                repo.setId(idGenerator.nextId());
                repo.setRepoKey(def.repoKey());
                repo.setName(def.name());
                repo.setType(def.type());
                repo.setGitlabUrl(def.gitlabUrl());
                repo.setTechStack(def.techStack());
                repo.setResponsibility(def.responsibility());
                repo.setDefaultBranch("main");
                repo.setStatus(RepoStatus.ACTIVE);
                repo.setAuthMode("TOKEN");
                repo.setOwnerId(owner.getId());
                repo.setCreatedAt(Instant.now());
                repo.setUpdatedAt(Instant.now());
                repo = repoRepository.save(repo);
            }
            repos.put(def.repoKey(), repo);
        }
        return repos;
    }

    /**
     * 给 ④ 之前 / ④ 待确认的演示需求补「涉及仓库」关联（source=MANUAL，reason=演示数据）。
     *
     * <p><b>为什么 MANUAL + humanOverridden=true</b>：ReqRepoLink 没有 confirmed 字段，④ 确认前门禁
     * 的口径为「至少 1 条人工指定（MANUAL）或人工改过（humanOverridden）的关联，或存在
     * REPO_LINK_CONFIRM 审计留痕」。补成 MANUAL 等价于「已人工确认」，老数据在门禁上线后仍可推进。</p>
     *
     * @param repos    演示仓库映射（seedDemoRepos 返回）
     * @param operator 关联创建人（需求管理员）
     * @param targets  需要补链的演示需求（r1/r2/r3/r4）
     */
    private void seedDemoRepoLinks(java.util.Map<String, Repo> repos, User operator, Requirement... targets) {
        String[][] plan = {
                // r1 个人手机银行转账限额管理优化：移动端 + 后端双仓库
                {"mb-app", "core-account-backend"},
                // r2 信用卡分期提前还款流程优化：信贷后端
                {"credit-loan-backend"},
                // r3 企业对公账户线上开户流程：核心账户后端
                {"core-account-backend"},
                // r4 个人理财产品线上申购：移动端 + 理财后端
                {"mb-app", "credit-loan-backend"},
        };
        for (int i = 0; i < targets.length && i < plan.length; i++) {
            Requirement req = targets[i];
            for (String repoKey : plan[i]) {
                Repo repo = repos.get(repoKey);
                if (repo == null) {
                    continue;
                }
                if (reqRepoLinkRepository.findByRequirementIdAndRepoId(req.getId(), repo.getId()).isPresent()) {
                    continue;
                }
                ReqRepoLink link = new ReqRepoLink();
                link.setId(idGenerator.nextId());
                link.setRequirementId(req.getId());
                link.setRepoId(repo.getId());
                link.setSource(LinkSource.MANUAL);
                link.setReason("演示数据");
                link.setHumanOverridden(true);
                link.setCreatedBy(operator.getId());
                link.setCreatedAt(Instant.now());
                link.setUpdatedAt(Instant.now());
                reqRepoLinkRepository.save(link);
            }
        }
    }

    /**
     * 存量库幂等补齐：3 个演示仓库 + ④ 及之前演示需求的 ReqRepoLink（<b>每次启动都执行</b>）。
     *
     * <p>与「空库全量播种」完全解耦：不依赖 {@code dev} 等空库分支内的局部变量，owner 自行解析
     * （第一个 PLATFORM_ADMIN，否则任意一个已存在用户）。空库时库中无用户 → 直接返回，
     * 交由 {@link #run(ApplicationArguments)} 的空库分支按 dev 创建，行为与改造前一致。</p>
     *
     * <p>幂等口径：仓库按 {@code repo_key}、关联按 {@code (requirementId, repoId)} 判重，
     * 重复启动不重复插入、不触发唯一键冲突。</p>
     */
    private void seedDemoReposIfAbsent() {
        User owner = resolveSeedOwner();
        if (owner == null) {
            // 空库：还没有任何用户，owner 无法解析；仓库与关联由空库分支按 dev 创建。
            return;
        }
        long repoCountBefore = repoRepository.count();
        Map<String, Repo> repos = seedDemoRepos(owner);
        long repoCountAfter = repoRepository.count();
        if (repos.isEmpty()) {
            log.warn("演示仓库补齐跳过：仓库创建结果为空");
            return;
        }
        int createdLinks = seedDemoRepoLinksForExistingRequirements(repos, owner);
        log.info("存量库幂等补齐完成：仓库总数 {} -> {}（本次新增 {} 个），需求仓库关联新增 {} 条",
                repoCountBefore, repoCountAfter, repoCountAfter - repoCountBefore, createdLinks);
    }

    /**
     * 解析演示数据的 owner：优先第一个 PLATFORM_ADMIN，否则任意一个已存在用户。
     *
     * @return owner 用户；库中无任何用户时返回 {@code null}
     */
    private User resolveSeedOwner() {
        List<User> admins = userRepository.findByRole("PLATFORM_ADMIN");
        if (!admins.isEmpty()) {
            return admins.get(0);
        }
        List<User> all = userRepository.findAll();
        return all.isEmpty() ? null : all.get(0);
    }

    /**
     * 给「④ 及之前」的<b>演示</b>需求补「涉及仓库」关联（source=MANUAL，reason=演示数据），幂等。
     *
     * <p>存量库升级场景下原始的 {@code r1..r4} 局部引用不存在，故改为<b>按状态查询</b>：
     * 只取 {@link #PRE_FEATURE_CONFIRM_STATUSES}；已过 ④ 的需求（{@code BLOCKED} /
     * {@code REPORT_PENDING_CONFIRM} / {@code COMPLETED} 等）<b>一律不补</b>，避免污染历史数据的返工路径。</p>
     *
     * <p>取值范围限定在演示计划（{@link #DEMO_PLAN_CODES}）下的需求：这是「只修演示存量数据」的边界，
     * 真实需求仍必须由人在「仓库与交付设定」里确认仓库，门禁不被架空。</p>
     *
     * <p>仓库语义只按 {@link #DEMO_REQ_FILE_REPOS} 的固定编号命中（见 {@link #demoRepoKeysOf(Requirement)}）：
     * 命中不到的需求整条跳过，<b>不做任何默认仓库退化</b>——错关联比不关联更糟（对公需求被挂到移动端仓库），
     * 且退化会让 ④ 门禁对「演示计划下新建的需求」形同虚设。</p>
     *
     * @param repos    演示仓库映射（{@link #seedDemoRepos(User)} 返回，按 repoKey 索引）
     * @param operator 关联创建人（演示数据 owner）
     * @return 本次新增的关联条数
     */
    private int seedDemoRepoLinksForExistingRequirements(Map<String, Repo> repos, User operator) {
        java.util.Set<Long> demoPlanIds = new java.util.HashSet<>();
        for (String planCode : DEMO_PLAN_CODES) {
            planRepository.findByPlanCode(planCode)
                    .map(RequirementPlan::getId)
                    .ifPresent(demoPlanIds::add);
        }
        if (demoPlanIds.isEmpty()) {
            return 0;
        }
        int created = 0;
        for (Requirement req : requirementRepository.findByStatusIn(PRE_FEATURE_CONFIRM_STATUSES)) {
            if (req.getPlanId() == null || !demoPlanIds.contains(req.getPlanId())) {
                continue;
            }
            if (Boolean.TRUE.equals(req.getArchived())) {
                continue;
            }
            // 幂等：已有任意关联则整体跳过（不追加、不覆盖人工/历史关联）
            if (reqRepoLinkRepository.countByRequirementId(req.getId()) > 0) {
                continue;
            }
            // 只按固定编号命中预置演示需求；命中不到则跳过，绝不退化到任意默认仓库，
            // 否则「对公开户类需求被挂到移动端仓库」这类错关联会把演示数据写坏。
            List<String> repoKeys = demoRepoKeysOf(req);
            if (repoKeys.isEmpty()) {
                log.debug("存量需求补链跳过：非预置演示需求（code={}, title={}）",
                        req.getCode(), req.getTitle());
                continue;
            }
            for (String repoKey : repoKeys) {
                Repo repo = repos.get(repoKey);
                if (repo == null) {
                    continue;
                }
                if (reqRepoLinkRepository
                        .findByRequirementIdAndRepoId(req.getId(), repo.getId()).isPresent()) {
                    continue;
                }
                ReqRepoLink link = new ReqRepoLink();
                link.setId(idGenerator.nextId());
                link.setRequirementId(req.getId());
                link.setRepoId(repo.getId());
                link.setSource(LinkSource.MANUAL);
                link.setReason("演示数据");
                link.setHumanOverridden(true);
                link.setCreatedBy(operator.getId());
                link.setCreatedAt(Instant.now());
                link.setUpdatedAt(Instant.now());
                reqRepoLinkRepository.save(link);
                created++;
                log.info("存量需求补链：{} {} -> {}", req.getCode(), req.getTitle(), repoKey);
            }
        }
        return created;
    }

    /**
     * 演示需求 → 演示仓库业务键的映射（沿用原 plan 数组语义）。
     *
     * <p>匹配依据<b>只有一条</b>：{@link #DEMO_REQ_FILE_REPOS} 按 {@code req.getCode()} 精确命中
     * （覆盖「标题被改过但编号未变」的存量库）。命中不到就返回空列表，调用方 {@code continue} 跳过。</p>
     *
     * <p>为什么<b>不看标题</b>：标题关键词会让「演示计划下新建的需求」仅凭标题就自动补链，从而绕过
     * ④「涉及仓库」门禁——补链只应服务于 4 条<b>预置</b>演示需求的升级兼容，不能扩大到任意新建需求。</p>
     *
     * @param req 待补链的演示需求
     * @return 需要关联的仓库业务键列表；非预置演示需求（编号未命中）时返回<b>空列表</b>（不返回 null）
     */
    private List<String> demoRepoKeysOf(Requirement req) {
        // 唯一依据：历史演示需求固定编号（标题被改过也能修复）
        List<String> byCode = req.getCode() == null ? null : DEMO_REQ_FILE_REPOS.get(req.getCode());
        // 未命中固定编号：不做任何推测（尤其不按标题关键词），交由调用方跳过
        return byCode == null ? List.of() : byCode;
    }

    private User user(String username, String name, String role, String dept, Long roleId) {
        User u = new User();
        u.setId(idGenerator.nextId());
        u.setUsername(username);
        u.setName(name);
        u.setPasswordHash(passwordEncoder.encode("123456"));
        u.setRole(role);
        u.setDepartment(dept);
        u.setEmail(username + "@bank.demo");
        // 缺陷 A（数据层）：演示用户预置 Git 身份，否则 ⑤ 提交身份三级取值全空、
        // 提交身份预览永远「解析失败」。gitName 用中文姓名；gitEmail 域取白名单内的
        // DEMO_GIT_EMAIL_DOMAIN（不能用登录邮箱域 @bank.demo，理由见常量注释）；
        // 域在白名单内 → 与「域校验通过即置 verified」的既有口径一致。
        u.setGitName(name);
        u.setGitEmail(username + "@" + DEMO_GIT_EMAIL_DOMAIN);
        u.setGitEmailVerified(true);
        u.setActive(true);
        u.setCreatedAt(Instant.now());
        u.setUpdatedAt(Instant.now());
        userRepository.save(u);
        UserRole ur = new UserRole();
        ur.setId(idGenerator.nextId());
        ur.setUserId(u.getId());
        ur.setRoleId(roleId);
        ur.setCreatedAt(Instant.now());
        userRoleRepository.save(ur);
        return u;
    }

    private RequirementPlan plan(String code, String name, int year, User owner) {
        RequirementPlan p = new RequirementPlan();
        p.setId(idGenerator.nextId());
        p.setPlanCode(code);
        p.setName(name);
        p.setYear(year);
        p.setDescription("由需求管理部统一维护，需求可随时增量新增。");
        p.setOwnerId(owner.getId());
        p.setStatus(PlanStatus.IN_PROGRESS);
        p.setCreatedAt(Instant.now());
        p.setUpdatedAt(Instant.now());
        return planRepository.save(p);
    }

    private Requirement requirement(String title, RequirementPlan plan, User submitter,
                                    RequirementStatus status, LocalDate dev, LocalDate test, LocalDate release) {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode(codeGenerator.nextRequirementCode(plan.getPlanCode()));
        r.setTitle(title);
        r.setContentText("# " + title + " 需求说明书\n\n一、背景：为提升客户体验与作业效率，拟对现有流程进行线上化改造。\n"
                + "二、范围：覆盖申请、审核、办理、查询全流程。\n三、约束：满足监管合规要求，全程留痕可审计。");
        r.setSourceFilename(title + ".md");
        r.setSourceUrl("requirement-docs/" + r.getId() + "/" + title + ".md");
        r.setPlanId(plan.getId());
        r.setStatus(status);
        r.setPlanDevDate(dev);
        r.setPlanTestDate(test);
        r.setPlanReleaseDate(release);
        r.setSubmitterId(submitter.getId());
        r.setCurrentOwnerId(submitter.getId());
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private void reviewOf(Requirement r) {
        MockAiService.ReviewOutput out = mockAiService.generateReview(r);
        ReviewRecord record = new ReviewRecord();
        record.setId(idGenerator.nextId());
        record.setRequirementId(r.getId());
        record.setScore(out.score());
        record.setDimensionsJson(com.bank.aird.common.JsonUtil.toJson(out.dimensions()));
        record.setP0IssuesJson(com.bank.aird.common.JsonUtil.toJson(out.p0Issues()));
        record.setP1IssuesJson(com.bank.aird.common.JsonUtil.toJson(out.p1Issues()));
        record.setP0OpenCount(out.p0Open());
        record.setP1OpenCount(out.p1Open());
        record.setDecision(out.decision());
        record.setReviewOpinion(out.reviewOpinion());
        record.setModificationSuggestionsJson(com.bank.aird.common.JsonUtil.toJson(out.modificationSuggestions()));
        record.setClarificationQuestionsJson(com.bank.aird.common.JsonUtil.toJson(out.clarificationQuestions()));
        record.setCreatedAt(Instant.now());
        record.setUpdatedAt(Instant.now());
        reviewRecordRepository.save(record);
        r.setTotalScore(out.score());
        r.setP0Unclosed(out.p0Open());
        r.setP1Unclosed(out.p1Open());
        r.setDecision(out.decision());
        requirementRepository.save(r);
    }

    private void specOf(Requirement r) {
        String markdown = mockAiService.generateSpecMarkdown(r);
        SpecDocument doc = new SpecDocument();
        doc.setId(idGenerator.nextId());
        doc.setRequirementId(r.getId());
        doc.setContentMarkdown(markdown);
        doc.setContentHtml(specDocService.markdownToHtml(markdown));
        doc.setVersion(1);
        doc.setStatus(DocStatus.GENERATED);
        doc.setCreatedAt(Instant.now());
        doc.setUpdatedAt(Instant.now());
        specDocumentRepository.save(doc);
    }

    /** 生成特性/故事/AC（3 特性 × 2~3 故事，含故事点/任务模板 ID/牵头人）。 */
    private List<UserStory> seedFeaturesStories(Requirement r, User dev, User reqm, boolean leaders) {
        List<UserStory> stories = new java.util.ArrayList<>();
        List<MockAiService.FeatureDraft> drafts = mockAiService.generateFeaturesAndStories(r);
        int fi = 0;
        for (MockAiService.FeatureDraft fd : drafts) {
            fi++;
            Feature f = new Feature();
            f.setId(idGenerator.nextId());
            f.setCode(codeGenerator.nextFeatureCode(r.getCode()));
            f.setRequirementId(r.getId());
            f.setName(fd.name());
            f.setDescription(fd.description());
            f.setSource(SourceEnum.AI_GENERATED);
            f.setLeader(leaders ? (fi % 2 == 0 ? reqm.getId() : dev.getId()) : null);
            f.setCreatedAt(Instant.now());
            f.setUpdatedAt(Instant.now());
            featureRepository.save(f);
            FeaturePhaseRecord rec = new FeaturePhaseRecord();
            rec.setId(idGenerator.nextId());
            rec.setFeatureId(f.getId());
            rec.setRequirementId(r.getId());
            rec.setCreatedAt(Instant.now());
            rec.setUpdatedAt(Instant.now());
            phaseRecordRepository.save(rec);
            int si = 0;
            for (MockAiService.StoryDraft sd : fd.stories()) {
                si++;
                UserStory s = new UserStory();
                s.setId(idGenerator.nextId());
                s.setCode(codeGenerator.nextStoryCode(r.getCode()));
                s.setRequirementId(r.getId());
                s.setFeatureId(f.getId());
                s.setTitle(sd.title());
                s.setDescription(sd.description());
                s.setStoryPoint(sd.storyPoint());
                s.setStoryPointSource("AI_ESTIMATED");
                s.setTaskTemplateId(sd.taskTemplateId());
                s.setPriority(sd.priority());
                s.setSource(SourceEnum.AI_GENERATED);
                s.setLeader(leaders ? (si % 2 == 0 ? dev.getId() : reqm.getId()) : null);
                s.setCreatedAt(Instant.now());
                s.setUpdatedAt(Instant.now());
                userStoryRepository.save(s);
                int acSeq = 1;
                for (String acContent : sd.acs()) {
                    AcceptanceCriteria ac = new AcceptanceCriteria();
                    ac.setId(idGenerator.nextId());
                    ac.setUserStoryId(s.getId());
                    ac.setCode("AC-" + s.getCode() + "-" + String.format("%02d", acSeq++));
                    ac.setContent(acContent);
                    ac.setStatus(AcStatus.NOT_CLARIFIED);
                    ac.setCreatedAt(Instant.now());
                    ac.setUpdatedAt(Instant.now());
                    acRepository.save(ac);
                }
                s.setAcceptanceCriteria(String.join("；", sd.acs()));
                userStoryRepository.save(s);
                stories.add(s);
            }
        }
        return stories;
    }

    /** ⑤⑥⑦ 全部通过（round=2 必达标）。 */
    private void passAllAutoLoopStages(Requirement r, List<UserStory> stories) {
        for (MergedStageEnum stage : new MergedStageEnum[]{
                MergedStageEnum.CODE_GEN_REVIEW, MergedStageEnum.UNIT_TEST_VERIFY, MergedStageEnum.API_CASE_TEST}) {
            for (UserStory s : stories) {
                artifactResultService.upsertAll(r.getId(), stage, s.getId(),
                        mockAiService.generateFileResults(r, s, stage, 2, false), 2);
            }
        }
    }

    /**
     * 种子测试报告：覆盖率<b>从已播种的 artifact_result 聚合</b>，与
     * {@code PipelineService.generateTestReport:199-270} 走同一条路。
     *
     * <p><b>为什么不能写死数字</b>：原来这里传的是
     * {@code CoverageSample.of(93.5) / of(100.0) / of(100.0)}，而 {@link #passAllAutoLoopStages}
     * 已经把 ⑤⑥⑦ 的真实文件级结果落进了 {@code artifact_result}。结果是同一份演示数据里，
     * 报告表格写着「93.5% 达标」，而下游 ⑥⑦ 面板显示的是另一组数字——两处都自称来自执行结果。</p>
     *
     * <p>更要紧的是口径：写死的 93.5 与「未采集不是 0」那套三态没有任何关系。三态改完之后，
     * 只有<b>新生成的</b>报告会走新口径，种子报告还停在旧口径上——用户打开 8080 看到的第一份
     * 报告，恰好是全篇「达标」的那一份，会以为改了个寂寞。</p>
     *
     * <p>聚合不出来时如实给「未采集」，绝不补一个好看的默认值。聚合逻辑与 PipelineService
     * 重复是这次刻意接受的：种子数据在启动早期执行，直接复用 {@link PipelineService} 会引入
     * 对整个 AI 网关与状态机的依赖。两边读的是同一批 {@code artifact_result} 行、同一组
     * metrics 键，所以数字一致；差异只在于这里不做版本号递增与状态推进。</p>
     */
    private void testReportOf(Requirement r) {
        List<UserStory> stories = userStoryRepository.findByRequirementId(r.getId());

        int totalCases = 0;
        double lineSum = 0;
        double branchSum = 0;
        double apiSum = 0;
        int lineCount = 0;
        int branchCount = 0;
        int apiCount = 0;

        for (MergedStageEnum stage : new MergedStageEnum[]{
                MergedStageEnum.UNIT_TEST_VERIFY, MergedStageEnum.API_CASE_TEST}) {
            for (Map<String, Object> group : artifactResultService.groupByStory(r.getId(), stage)) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> files = (List<Map<String, Object>>) group.get("files");
                for (Map<String, Object> f : files) {
                    if (!(f.get("metrics") instanceof Map<?, ?> m)) {
                        continue;
                    }
                    if (m.get("caseCount") instanceof Number n) {
                        totalCases += n.intValue();
                    }
                    // 只认真实回填的字段；缺了就不计入计数，不补 0
                    if (m.get("lineCoverage") instanceof Number n) {
                        lineSum += n.doubleValue();
                        lineCount++;
                    }
                    if (m.get("branchCoverage") instanceof Number n) {
                        branchSum += n.doubleValue();
                        branchCount++;
                    }
                    if (m.get("apiCoverage") instanceof Number n) {
                        apiSum += n.doubleValue();
                        apiCount++;
                    }
                }
            }
        }

        CoverageSample avgLine = lineCount == 0
                ? CoverageSample.notCollected() : CoverageSample.of(lineSum / lineCount);
        CoverageSample avgBranch = branchCount == 0
                ? CoverageSample.notCollected() : CoverageSample.of(branchSum / branchCount);
        CoverageSample apiCoverage = apiCount == 0
                ? CoverageSample.notCollected() : CoverageSample.of(apiSum / apiCount);

        TestReport tr = new TestReport();
        tr.setId(idGenerator.nextId());
        tr.setRequirementId(r.getId());
        tr.setContentMarkdown(mockAiService.generateTestReport(r, stories.size(), totalCases,
                avgLine, avgBranch, apiCoverage));
        tr.setVersion(1);
        tr.setCreatedAt(Instant.now());
        testReportRepository.save(tr);
    }

    private void approval(Requirement r, MergedStageEnum stage, StageAction action, User operator, String comment) {
        StageApproval sa = new StageApproval();
        sa.setId(idGenerator.nextId());
        sa.setRequirementId(r.getId());
        sa.setStage(stage.name());
        sa.setAction(action);
        sa.setOperatorId(operator.getId());
        sa.setOperatorName(operator.getName());
        sa.setOperatorRole(operator.getRole());
        sa.setOperateTime(Instant.now());
        sa.setComment(comment);
        stageApprovalRepository.save(sa);
    }

    private void fullApprovals(Requirement r, User reqm, User dev) {
        approval(r, MergedStageEnum.REQUIREMENT_REVIEW, StageAction.APPROVE, reqm, "评审通过");
        approval(r, MergedStageEnum.SPEC_REVIEW, StageAction.APPROVE, dev, "确认需规");
        approval(r, MergedStageEnum.FEATURE_STORY, StageAction.APPROVE, reqm, "确认特性与故事");
        approval(r, MergedStageEnum.TEST_REPORT, StageAction.APPROVE, dev, "确认完成全流程");
    }

    private void blockRecord(Requirement r, MergedStageEnum stage, String reason, int retry, int max) {
        StageBlockRecord record = new StageBlockRecord();
        record.setId(idGenerator.nextId());
        record.setRequirementId(r.getId());
        record.setStage(stage);
        record.setReason(reason);
        record.setRetryRounds(retry);
        record.setMaxRetryRounds(max);
        record.setCreatedAt(Instant.now());
        blockRecordRepository.save(record);
    }

    private Sprint sprint(String code, String name, LocalDate start, LocalDate end, SprintStatus status) {
        Sprint s = new Sprint();
        s.setId(idGenerator.nextId());
        s.setCode(code);
        s.setName(name);
        s.setStartDate(start);
        s.setEndDate(end);
        s.setStatus(status);
        s.setCreatedAt(Instant.now());
        s.setUpdatedAt(Instant.now());
        return sprintRepository.save(s);
    }

    private void assign(UserStory story, Sprint sprint, User operator, String reason) {
        Long from = story.getSprintId();
        story.setSprintId(sprint.getId());
        userStoryRepository.save(story);
        history(story, from, sprint.getId(), operator, reason);
    }

    private void history(UserStory story, Long fromSprintId, Long toSprintId, User operator, String reason) {
        StorySprintHistory h = new StorySprintHistory();
        h.setId(idGenerator.nextId());
        h.setUserStoryId(story.getId());
        h.setFromSprintId(fromSprintId);
        h.setToSprintId(toSprintId);
        h.setOperatorId(operator.getId());
        h.setOperatorName(operator.getName());
        h.setOperateTime(Instant.now());
        h.setReason(reason);
        historyRepository.save(h);
    }

    private ReleasePlan releasePlan(String name, LocalDate date, ReleaseStatus status, User creator) {
        ReleasePlan p = new ReleasePlan();
        p.setId(idGenerator.nextId());
        p.setReleaseCode(codeGenerator.nextReleaseCode(date.getYear()));
        p.setName(name);
        p.setReleaseDate(date);
        p.setStatus(status);
        p.setCreatedBy(creator.getId());
        p.setCreatedAt(Instant.now());
        p.setUpdatedAt(Instant.now());
        return releasePlanRepository.save(p);
    }

    /** 按需求加入投产项（需求 → 特性 → 故事三级 parentId 链）。 */
    private void addRequirementItems(ReleasePlan plan, Requirement req) {
        ReleaseItem reqItem = releaseItem(plan, ItemTypeEnum.REQUIREMENT, req.getId(),
                req.getCode() + " " + req.getTitle(), null);
        for (Feature f : featureRepository.findByRequirementId(req.getId())) {
            ReleaseItem fItem = releaseItem(plan, ItemTypeEnum.FEATURE, f.getId(),
                    f.getCode() + " " + f.getName(), reqItem.getId());
            for (UserStory s : userStoryRepository.findByFeatureId(f.getId())) {
                releaseItem(plan, ItemTypeEnum.USER_STORY, s.getId(),
                        s.getCode() + " " + s.getTitle(), fItem.getId());
            }
        }
    }

    private ReleaseItem releaseItem(ReleasePlan plan, ItemTypeEnum type, Long itemId, String name, Long parentId) {
        ReleaseItem item = new ReleaseItem();
        item.setId(idGenerator.nextId());
        item.setReleasePlanId(plan.getId());
        item.setItemType(type);
        item.setItemId(itemId);
        item.setItemName(name);
        item.setParentId(parentId);
        item.setCreatedAt(Instant.now());
        return releaseItemRepository.save(item);
    }

    // ---------- Skill / 模板 / 模型 ----------

    private void seedSkills(User admin) {
        record SkillDef(SkillStageEnum stage, String code, String name, String prompt) {
        }
        List<SkillDef> defs = List.of(
                new SkillDef(SkillStageEnum.REQUIREMENT_REVIEW, "feasibility_review", "需求可行性评审",
                        "# 角色\n你是资深需求评审专家。\n# 任务\n对需求说明书进行可行性打分（0-100），输出 P0/P1 未闭环问题、评审意见、修改建议与待澄清问题。\n# 输出要求\nJSON：score/p0_open_count/p1_open_count/review_opinion/modification_suggestions/clarification_questions。"),
                new SkillDef(SkillStageEnum.SPEC_GENERATE, "spec_writing", "需求规格说明书生成",
                        "# 角色\n你是资深需求分析师。\n# 任务\n基于需求说明书编写需求规格说明书（背景/目标/功能要求/非功能要求/验收标准）。\n# 输出要求\nMarkdown 结构化文档。"),
                new SkillDef(SkillStageEnum.SPEC_REVIEW, "spec_review", "需规评审",
                        "# 角色\n你是资深架构师。\n# 任务\n评审需求规格说明书的完整性与可实现性，输出评审结论。（当前为人工评审阶段，Skill 为占位）"),
                new SkillDef(SkillStageEnum.FEATURE_STORY_GENERATE, "feature_story_generation", "特性与用户故事生成",
                        "# 角色\n你是资深敏捷教练。\n# 任务\n将需规拆解为特性清单与用户故事清单（as a... I want... so that），为每条故事生成 AC、预估故事点并判定任务模板 ID。\n# 输出要求\nJSON：features[]/stories[]/acceptanceCriteria[]/storyPoint/taskTemplateId。"),
                new SkillDef(SkillStageEnum.CODE_GENERATE, "code_gen", "代码生成",
                        "# 角色\n你是资深 Java 工程师。\n# 任务\n按用户故事生成分层代码（Controller/Service/Repository），遵循行内编码规范。"),
                new SkillDef(SkillStageEnum.CODE_REVIEW, "code_review", "代码评审",
                        "# 角色\n你是资深代码评审专家。\n# 任务\n评审生成代码，按 Blocker/Critical/Major/Minor 分级输出问题清单与评分。"),
                new SkillDef(SkillStageEnum.UNIT_TEST_GENERATE, "unit_test_gen", "单元测试生成",
                        "# 角色\n你是资深测试开发工程师。\n# 任务\n为每个代码文件生成 JUnit 单元测试，覆盖正常/异常/边界路径。"),
                new SkillDef(SkillStageEnum.UNIT_TEST_VERIFY, "unit_test_verify", "单元测试验证",
                        "# 角色\n你是质量门禁守卫。\n# 任务\n执行 mvn test + JaCoCo，判定行覆盖率≥90%、分支覆盖率100%、用例通过率100%。"),
                new SkillDef(SkillStageEnum.API_CASE_GENERATE, "api_case_gen", "接口案例生成",
                        "# 角色\n你是接口测试专家。\n# 任务\n为全部对外接口生成测试案例（含鉴权/异常/边界），输出接口覆盖清单。"),
                new SkillDef(SkillStageEnum.API_TEST, "api_test", "接口测试",
                        "# 角色\n你是质量门禁守卫。\n# 任务\n执行接口测试，判定接口覆盖率 100%、无阻断失败。"),
                new SkillDef(SkillStageEnum.TEST_REPORT, "test_report", "测试报告生成",
                        "# 角色\n你是测试经理。\n# 任务\n汇总单测/接口测试结果与质量门禁结论，生成测试报告（Markdown）。"));
        int sort = 0;
        for (SkillDef def : defs) {
            Skill skill = new Skill();
            skill.setId(idGenerator.nextId());
            skill.setSkillCode(def.code());
            skill.setName(def.name());
            skill.setDescription("内置默认技能包（" + def.stage().getLabel() + "）");
            skill.setStage(def.stage());
            skill.setDefaultVersion("1.0.0");
            skill.setLatestVersion("1.0.0");
            skill.setObsPrefix("skills/" + def.code() + "/1.0.0/");
            skill.setEnabled(true);
            skill.setBuiltin(true);
            skill.setIsDefault(true);
            skill.setSort(sort++);
            skill.setOwner(admin.getName());
            // V14：演示数据也写入时间戳（否则新库首次启动 Skill 管理页「更新时间」列为 '-'）
            skill.setCreatedAt(Instant.now().minus(java.time.Duration.ofDays(7)));
            skill.setUpdatedAt(Instant.now().minus(java.time.Duration.ofHours(2)));
            skillRepository.save(skill);
            String md = "---\nname: " + def.name() + "\nstage: " + def.stage().name()
                    + "\nversion: 1.0.0\n---\n\n" + def.prompt() + "\n";
            storageService.store(md.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    "skills/" + def.code() + "/1.0.0/SKILL.md");
            SkillVersion sv = new SkillVersion();
            sv.setId(idGenerator.nextId());
            sv.setSkillId(skill.getId());
            sv.setVersion("1.0.0");
            sv.setStatus("ENABLED");
            sv.setObsObjectKey("skills/" + def.code() + "/1.0.0/SKILL.md");
            sv.setFrontMatterJson(com.bank.aird.common.JsonUtil.toJson(
                    Map.of("name", def.name(), "stage", def.stage().name(), "version", "1.0.0")));
            sv.setPromptTemplate(def.prompt());
            sv.setContentSha256("builtin");
            skillVersionRepository.save(sv);
        }
    }

    private void seedTemplates(User admin) {
        Template t1 = new Template();
        t1.setId(idGenerator.nextId());
        t1.setType(TemplateType.REQ_SPEC);
        t1.setName("需求说明书默认模板（内置）");
        t1.setPlaceholderSchemaJson(com.bank.aird.common.JsonUtil.toJson(
                List.of("title", "background", "objective", "scope")));
        t1.setDefaultFlag(true);
        t1.setActive(true);
        t1.setUploadedBy(admin.getId());
        t1.setCreatedAt(Instant.now());
        templateRepository.save(t1);
        Template t2 = new Template();
        t2.setId(idGenerator.nextId());
        t2.setType(TemplateType.SRS);
        t2.setName("需规默认模板（内置）");
        t2.setPlaceholderSchemaJson(com.bank.aird.common.JsonUtil.toJson(
                List.of("title", "code", "background", "objective", "content", "features", "userStories")));
        t2.setDefaultFlag(true);
        t2.setActive(true);
        t2.setUploadedBy(admin.getId());
        t2.setCreatedAt(Instant.now());
        templateRepository.save(t2);
    }

    private void seedModelConfig() {
        ModelConfig cfg = new ModelConfig();
        cfg.setId(idGenerator.nextId());
        cfg.setName("Mock 内置模型（演示）");
        cfg.setBaseUrl("mock://local");
        cfg.setModel("mock-llm-v1");
        cfg.setTemperature(new BigDecimal("0.30"));
        cfg.setSupportsJsonSchema(true);
        cfg.setTimeout(300);
        cfg.setMaxRetries(2);
        cfg.setDefaultFlag(true);
        cfg.setActive(true);
        modelConfigRepository.save(cfg);
    }
}
