package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.common.BusinessException;
import com.bank.aird.config.InsightsConfig;
import com.bank.aird.dto.insights.InsightsStatusVO;
import com.bank.aird.dto.insights.InsightsSummaryVO;
import com.bank.aird.dto.insights.PatrolVO;
import com.bank.aird.dto.insights.SelfCheckVO;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.service.insights.InsightsPatrolService;
import com.bank.aird.service.insights.InsightsSelfCheckService;
import com.bank.aird.service.insights.InsightsSummaryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Set;

/**
 * 用量与质量看板接口（{@code /api/v1/insights}）—— <b>全部只读</b>。
 *
 * <p><b>本轮铁律（PRD N4）</b>：本控制器不写任何表、不发通知、不改变任何单据状态。
 * 任何一个方法里出现 {@code save} / {@code update} / {@code delete} 都是设计走偏。</p>
 *
 * <p><b>权限</b>：类级 {@code menu:insights}（照 {@code DataPurgeController.java:36} 范式），
 * 仅 PLATFORM_ADMIN / REQ_MANAGER / QA 持有（V44 授权 role 1/2/4）。未登录 401、无权限 403。</p>
 *
 * <p><b>开关语义（三处，缺一不可）</b></p>
 * <ol>
 *   <li>{@code /status} <b>不检查</b> {@code enabled}——它是前端唯一能知道"关着"的通道；</li>
 *   <li>其余三个方法首行检查 {@code enabled}，为 {@code false} 时抛
 *       {@link BusinessException#notFound} → 404（{@code GlobalExceptionHandler} 的 {@code case 404}）；</li>
 *   <li>关掉只影响"能不能算"，不影响"有没有权限"：403 永远先于 404，
 *       否则匿名用户能靠 404 与 403 的差别探测配置。</li>
 * </ol>
 *
 * <p><b>参数校验口径</b>：非法值一律 {@link BusinessException#badRequest} → 400，
 * 提示文案与 PRD §4.4 / 设计 §2.1 逐字一致。校验在边界做（400），
 * 服务内部的同一规则由 {@code InsightsWindow.assertSupported} 兜底——两处规则必须同步改，
 * 改动时先读 {@code service/insights/InsightsWindow.java} 的类注释。</p>
 */
@RestController
@RequestMapping("/api/v1/insights")
@PreAuthorize("hasAuthority('menu:insights')")
public class InsightsController extends BaseController {

    private static final Logger log = LoggerFactory.getLogger(InsightsController.class);

    /**
     * 看板支持的窗口天数集合。
     *
     * <p><b>与 {@code InsightsWindow.SUPPORTED_WINDOW_DAYS} 是同一份规则</b>：
     * 这里负责"非法入参 → 400"，那边负责"服务内部不变式"。分成两处是因为控制器是 API 边界，
     * 而窗口值对象要能被无 Spring 依赖的纯单测直接断言。改一处必须改另一处。</p>
     */
    private static final Set<Integer> SUPPORTED_WINDOW_DAYS = Set.of(7, 30, 90);

    /** M11 的 ai_mode 归一值全集（{@code null} 即 UNKNOWN，见设计 §2.1）。 */
    private static final Set<String> SUPPORTED_AI_MODES = Set.of("REAL", "MOCK", "UNKNOWN");

    private final InsightsConfig insightsConfig;
    private final InsightsSummaryService insightsSummaryService;
    private final InsightsPatrolService insightsPatrolService;
    private final InsightsSelfCheckService insightsSelfCheckService;

    /**
     * @param insightsConfig          看板配置（开关 + 默认窗口）
     * @param insightsSummaryService  四区聚合
     * @param insightsPatrolService   巡检 P1–P7（只报不处置）
     * @param insightsSelfCheckService 数据自检
     */
    public InsightsController(InsightsConfig insightsConfig,
                              InsightsSummaryService insightsSummaryService,
                              InsightsPatrolService insightsPatrolService,
                              InsightsSelfCheckService insightsSelfCheckService) {
        this.insightsConfig = insightsConfig;
        this.insightsSummaryService = insightsSummaryService;
        this.insightsPatrolService = insightsPatrolService;
        this.insightsSelfCheckService = insightsSelfCheckService;
    }

    /**
     * 开关探针 —— <b>唯一不检查 {@code enabled} 的方法</b>。
     *
     * <p>{@code enabled=false} 时仍返回 200 + {@code {enabled:false}}，前端据此给菜单加「（已关闭）」。
     * 前端调用带 {@code silent:true} 且失败按 {@code true} 处理：一次网络抖动不该让用户看到
     * "功能已关闭"（那会让人去改配置白折腾）。</p>
     *
     * @return 当前开关生效值
     */
    @GetMapping("/status")
    public ApiResponse<InsightsStatusVO> status() {
        return ApiResponse.ok(new InsightsStatusVO(insightsConfig.isEnabled()));
    }

    /**
     * 四区统计（A 吞吐 / B 卡点与质量 / C AI 执行 / D 认领与交付）。
     *
     * <p><b>T01 阶段状态</b>：本方法已完成开关判定与全部入参校验，聚合逻辑由 T03 接入
     * {@code InsightsSummaryService}；未接入前返回 {@code data=null}（不伪造统计值）。</p>
     *
     * @param windowDays 窗口天数，仅 7 / 30 / 90；缺省 30（常量，不读配置）
     * @param planId     计划筛选（只影响一区/二区/三区的取数范围）
     * @param stage      8 阶段名（{@link MergedStageEnum}），只影响二区
     * @param skillStage 11 Skill 阶段名（{@link SkillStageEnum}），只影响三区
     * @param model      模型名，精确匹配 {@code model_name}；匹配不到即空统计
     * @param aiMode     调用模式 REAL / MOCK / UNKNOWN，只影响三区
     * @return 四区统计
     */
    @GetMapping("/summary")
    public ApiResponse<InsightsSummaryVO> summary(
            @RequestParam(required = false) Integer windowDays,
            @RequestParam(required = false) Long planId,
            @RequestParam(required = false) String stage,
            @RequestParam(required = false) String skillStage,
            @RequestParam(required = false) String model,
            @RequestParam(required = false) String aiMode) {
        assertEnabled();
        int normalizedWindowDays = resolveWindowDays(windowDays);
        assertPlanId(planId);
        assertStage(stage);
        assertSkillStage(skillStage);
        assertAiMode(aiMode);
        log.debug("insights.summary 入参：windowDays={}, planId={}, stage={}, skillStage={}, model={}, aiMode={}",
                normalizedWindowDays, planId, stage, skillStage, model, aiMode);
        return ApiResponse.ok(insightsSummaryService.summary(normalizedWindowDays, Instant.now(),
                planId, stage, skillStage, model, aiMode));
    }

    /**
     * 巡检清单（P1–P7），<b>不使用窗口</b>（阈值全部走 {@code app.insights.patrol.*}）。
     *
     * <p><b>只报不处置</b>：本方法背后没有任何写操作，{@code readOnlyNotice} 把这句话
     * 下发给页面（服务端与页面说同一句话，出自 {@code InsightsPatrolService.READ_ONLY_NOTICE}）。</p>
     *
     * @return 巡检清单（含本次生效的 7 条阈值）
     */
    @GetMapping("/patrol")
    public ApiResponse<PatrolVO> patrol() {
        assertEnabled();
        return ApiResponse.ok(insightsPatrolService.patrol(Instant.now()));
    }

    /**
     * 数据自检（排障入口，可被运维直接 {@code curl}）。
     *
     * <p><b>为什么独立成接口</b>：summary 自己坏掉时（超时 / 空数据），仍要能诊断"到底是没数据还是算错了"。
     * 全库快照部分与窗口无关，窗口只是可选附加项。</p>
     *
     * @param windowDays 可选；不传则返回体中不含窗口扫描块。传了必须是 7 / 30 / 90
     * @return 自检快照
     */
    @GetMapping("/self-check")
    public ApiResponse<SelfCheckVO> selfCheck(@RequestParam(required = false) Integer windowDays) {
        assertEnabled();
        Integer normalizedWindowDays = windowDays == null ? null : resolveWindowDays(windowDays);
        log.debug("insights.self-check 入参：windowDays={}", normalizedWindowDays);
        return ApiResponse.ok(insightsSelfCheckService.selfCheck(normalizedWindowDays, Instant.now()));
    }

    /**
     * 开关判定：{@code enabled=false} → 404（等价于"该页面在本部署中不存在"）。
     *
     * <p>文案必须指名「配置关闭」，因为前端要把它与"路由打错"区分开：前者有救（改配置重启），
     * 后者是故障。设计 §5.2.1② 要求这条文案出现在页面上。</p>
     */
    private void assertEnabled() {
        if (!insightsConfig.isEnabled()) {
            throw BusinessException.notFound("用量看板已在配置中关闭（app.insights.enabled=false）");
        }
    }

    /**
     * 缺省窗口天数（<b>常量，不读配置</b>）。
     *
     * <p>为什么不是配置项：前端是「近 7 / 30 / 90 天」三个固定按钮，用户一进页面必然显式传
     * {@code windowDays}，所以 {@code windowDays == null} 这条分支<b>实际不可达</b>。
     * 曾经有一个 {@code app.insights.window-default-days} 键读它——那是"半死键"：
     * grep 得到读取点，但读取点永远不执行，改了配置没任何反应。
     * <b>留一个"改了永远不生效"的键，比没有这个键更糟</b>：运维会以为调了它就能改默认窗口。</p>
     *
     * <p>真要让它可配，得先让前端不写死默认值（从接口取），那是另一个改动，不在本轮。</p>
     */
    private static final int DEFAULT_WINDOW_DAYS = 30;

    /**
     * 归一窗口天数并断言取值合法。
     *
     * @param windowDays 入参，可为 {@code null}（缺省 30 —— 常量，不读配置，理由见 {@link #DEFAULT_WINDOW_DAYS}）
     * @return 归一后的天数（7 / 30 / 90）
     */
    private int resolveWindowDays(Integer windowDays) {
        int days = windowDays == null ? DEFAULT_WINDOW_DAYS : windowDays;
        if (!SUPPORTED_WINDOW_DAYS.contains(days)) {
            throw BusinessException.badRequest("windowDays 仅支持 7 / 30 / 90");
        }
        return days;
    }

    /**
     * 计划筛选入参校验。
     *
     * <p>不校验"计划是否存在"——照 {@code SystemController.java:125}「需求不存在/非法 ID 返回空页，不 404」
     * 的既有范式，不存在的计划返回空统计。但 {@code planId <= 0} 一定是调用方写错了，直接 400。</p>
     *
     * @param planId 计划 ID，可为 {@code null}
     */
    private void assertPlanId(Long planId) {
        if (planId != null && planId <= 0L) {
            throw BusinessException.badRequest("planId 必须为正整数");
        }
    }

    /**
     * 8 阶段筛选入参校验。
     *
     * @param stage {@link MergedStageEnum} 的名字，可为 {@code null}
     */
    private void assertStage(String stage) {
        if (stage == null) {
            return;
        }
        try {
            MergedStageEnum.valueOf(stage);
        } catch (IllegalArgumentException ex) {
            throw BusinessException.badRequest("非法阶段：" + stage);
        }
    }

    /**
     * 11 Skill 阶段筛选入参校验。
     *
     * @param skillStage {@link SkillStageEnum} 的名字，可为 {@code null}
     */
    private void assertSkillStage(String skillStage) {
        if (skillStage == null) {
            return;
        }
        try {
            SkillStageEnum.valueOf(skillStage);
        } catch (IllegalArgumentException ex) {
            throw BusinessException.badRequest("非法 Skill 阶段：" + skillStage);
        }
    }

    /**
     * 调用模式筛选入参校验。
     *
     * @param aiMode REAL / MOCK / UNKNOWN，可为 {@code null}
     */
    private void assertAiMode(String aiMode) {
        if (aiMode != null && !SUPPORTED_AI_MODES.contains(aiMode)) {
            throw BusinessException.badRequest("aiMode 仅支持 REAL / MOCK / UNKNOWN");
        }
    }
}
