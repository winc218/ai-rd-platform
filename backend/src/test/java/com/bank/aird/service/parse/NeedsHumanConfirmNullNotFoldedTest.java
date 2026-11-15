package com.bank.aird.service.parse;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.AiParseConfig;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.repository.SkillExecutionLogRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@code needsHumanConfirm} 变成 {@code Boolean} 之后，<b>两个把 Boolean 直接喂进 {@code if} 的地方
 * 仍然没有三态语义</b>——编译器不会报错，因为 {@code Boolean} → {@code boolean} 是合法自动拆箱。
 *
 * <p><b>这里原来有过什么</b>：{@code AiStructuredOutputService.java:180} 的
 * {@code if (outcome.parsed().needsHumanConfirm())} 和 {@code ParseQualityRecorder.java:99} 的
 * {@code if (parsed.needsHumanConfirm())}。两处在 null 上都会抛 {@code NullPointerException}，
 * 也就是说：一条本来就说不清结论的解析（没人写这个字段）会让<b>整个阶段</b>炸在留痕这一步。
 * 而把这两行顺手改成 {@code Boolean.TRUE.equals(...)} 只会把炸弹换成静音——
 * {@code statusOf} 会静默落到 {@code SUCCESS}，等于把「不知道」写成「成功」，
 * 比 NPE 更糟：NPE 至少会留下一条栈，SUCCESS 会被人当结论用。</p>
 *
 * <p><b>为什么这两条路径一定要有测试</b>：{@code ParsedJsonTriStateTest} 自己就用反射造了一个
 * {@code needsHumanConfirm=null} 的实例——「null 会出现」是本项目自己承认的语义。
 * 但那个测试只钉了 record 的<b>形状</b>（组件是 Boolean、null 装得进去），
 * 这两个<b>出口</b>一格都没覆盖。形状对、出口答错，正是这一整轮在清的那类缺陷。</p>
 *
 * <p>口径（与 {@code AiThreeState} 同一套三态词汇）：</p>
 * <ul>
 *   <li>{@code TRUE} → 要人工确认（{@code VALIDATION_FAILED}）；</li>
 *   <li>{@code FALSE} → 算过了，按降级与否给 {@code DEGRADED} / {@code SUCCESS}；</li>
 *   <li>{@code null} → <b>没人写</b>。日志：不打扰（{@code logIfNeeded} 只是打一行通知，
 *       不知道就不打，不该拦、也不该炸）；留痕：必须写成一个<b>不等于 SUCCESS</b> 的状态
 *       （{@code UNKNOWN}），让它在表里长成「不知道」，而不是「查过、很好」。</li>
 * </ul>
 */
class NeedsHumanConfirmNullNotFoldedTest {

    /** 目标 Schema（模拟结构化输出）。 */
    record Story(String id, String title, int point) {
    }

    private Logger logger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void attachAppender() {
        logger = (Logger) LoggerFactory.getLogger(AiStructuredOutputService.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
        appender.stop();
    }

    private AiStructuredOutputService serviceReturning(AiJsonParser.ParsedJson parsed) {
        MockEnvironment env = new MockEnvironment();
        AiParseConfig cfg = new AiParseConfig(env);
        ResilientJsonParser parser = mock(ResilientJsonParser.class);
        when(parser.parse(any(), any())).thenReturn(parsed);
        // requirementId 传 null → 质量留痕短路（不触库），这里只验证日志那一条出口
        return new AiStructuredOutputService(parser,
                new ParseQualityRecorder(null, cfg, new IdGenerator()),
                new AiPromptEnhancer(), cfg);
    }

    private String logText() {
        StringBuilder sb = new StringBuilder();
        for (ILoggingEvent e : appender.list) {
            sb.append(e.getFormattedMessage()).append('\n');
        }
        return sb.toString();
    }

    // ---------- 出口一：AiStructuredOutputService.logIfNeeded ----------

    /**
     * null = 没人写结论。这条日志的语义是「请人去看一眼」，而系统此刻并不知道要不要看，
     * 所以它既不该打，也不该把整个阶段炸掉。
     */
    @Test
    @DisplayName("出口一：needsHumanConfirm=null 时不许抛 NPE，也不许打「需人工确认」日志")
    void logIfNeededIgnoresUnknown() {
        AiStructuredOutputService svc = serviceReturning(
                new AiJsonParser.ParsedJson("{}", 2, false, null));

        AiStructuredOutputService.StageParseResult<Story> result = svc.parseStage(
                AiStructuredOutputService.STAGE_REQ_REVIEW, null, "mock", "{}", Story.class);

        assertEquals(2, result.level(), "前提：这一行确实带了一个真级别");
        String log = logText();
        assertTrue(!log.contains("需人工确认"),
                "null 是「没人写」，不是「要人工确认」——替写的人答这一句，就是这一整轮在清的那个病：\n" + log);
    }

    /** 反向控制：{@code TRUE} 仍然要打。没有这一条，「不打」可能只是整段日志被删了。 */
    @Test
    @DisplayName("出口一对照：needsHumanConfirm=TRUE 时照旧打出「需人工确认」")
    void logIfNeededStillLogsWhenDecidedTrue() {
        AiStructuredOutputService svc = serviceReturning(
                new AiJsonParser.ParsedJson("{}", 4, true, Boolean.TRUE));

        svc.parseStage(AiStructuredOutputService.STAGE_REQ_REVIEW, null, "mock", "{}", Story.class);

        assertTrue(logText().contains("需人工确认"),
                "TRUE 必须照旧打日志，否则「null 不打」可能只是日志整段丢了：\n" + logText());
    }

    // ---------- 出口二：ParseQualityRecorder.statusOf ----------

    private final List<SkillExecutionLog> saved = new ArrayList<>();

    private SkillExecutionLog recordAndCapture(int level, boolean degraded, Boolean confirm) {
        saved.clear();
        SkillExecutionLogRepository repo = mock(SkillExecutionLogRepository.class);
        when(repo.save(any(SkillExecutionLog.class))).thenAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
        AiParseConfig cfg = mock(AiParseConfig.class);
        when(cfg.isRecordQuality()).thenReturn(true);
        new ParseQualityRecorder(repo, cfg, new IdGenerator())
                .record(2001L, "REPO_SCOPE_RESOLVE", "deepseek-flash",
                        new AiJsonParser.ParsedJson("{}", level, degraded, confirm), false, 120L);
        assertEquals(1, saved.size(), "打开 record-quality 后必须落一行，实际=" + saved.size());
        return saved.get(0);
    }

    /**
     * 最要害的一条。{@code ParseQualityRecorder.java:99} 现在这行 null 直接 NPE；
     * 顺手改成 {@code Boolean.TRUE.equals} 之后会静默落成 {@code SUCCESS}。</p>
     *
     * <p>{@code SUCCESS} 会被下游当结论用（列表里绿标签、按阶段聚合统计），
     * 「不知道」混进「成功」之后再也分不出来——V29 给 {@code parse_level_state}
     * 定的口径是「NULL 只可能是漏写」，{@code exec_status} 这里不能让同一件事反着来。
     */
    @Test
    @DisplayName("出口二：needsHumanConfirm=null 时 exec_status 不许是 SUCCESS（抓 NPE 与静默 SUCCESS 两种退化）")
    void statusOfUnknownIsNeverSuccess() {
        SkillExecutionLog row = recordAndCapture(2, false, null);

        assertEquals(2, row.getParseLevel(), "前提：这一行确实带了真级别");
        assertNotEquals(ParseQualityRecorder.STATUS_SUCCESS, row.getExecStatus(),
                "「没人写要不要人工确认」被留痕成 SUCCESS —— 这一行会在列表里显示成绿色成功标签，"
                        + "而它其实什么都没被判断过。实际=" + row.getExecStatus());
        // 期望值刻意写成字面量：写成常量的话，常量还没定义时编译不过，
        // 编译失败不算合格的 RED（旧代码上根本没跑起来）。字面量能让它在旧代码上真跑并 NPE。
        assertEquals("UNKNOWN", row.getExecStatus(),
                "不知道就该写成不知道，实际=" + row.getExecStatus());
    }

    /** 空结论不许被「降级」这件无关的事顺手盖掉：L3 且 null 仍然是未知，不是 DEGRADED。 */
    @Test
    @DisplayName("出口二：L3 降级 + needsHumanConfirm=null → 仍是 UNKNOWN，不借 DEGRADED 遮过去")
    void unknownIsNotMaskedByDegraded() {
        SkillExecutionLog row = recordAndCapture(3, true, null);

        assertEquals("UNKNOWN", row.getExecStatus(),
                "降级说的是「解析质量差」，与「要不要人看」是两个事实；用 DEGRADED 顶替未知，"
                        + "等于把「没人判断」藏在「质量差」后面。实际=" + row.getExecStatus());
    }

    /** 反向控制：有结论的两种取值仍然按原样落，别把三态改成「一律 UNKNOWN」。 */
    @Test
    @DisplayName("出口二对照：TRUE → VALIDATION_FAILED，FALSE → SUCCESS/DEGRADED 照旧")
    void decidedValuesStillMapAsBefore() {
        assertEquals(ParseQualityRecorder.STATUS_HUMAN_CONFIRM,
                recordAndCapture(4, true, Boolean.TRUE).getExecStatus(),
                "TRUE 是「查过了、要人工核对」，与「不知道」不是一回事");
        assertEquals(ParseQualityRecorder.STATUS_SUCCESS,
                recordAndCapture(2, false, Boolean.FALSE).getExecStatus(),
                "FALSE 是「查过了、不需要」，必须仍然落 SUCCESS");
        assertEquals(ParseQualityRecorder.STATUS_DEGRADED,
                recordAndCapture(3, true, Boolean.FALSE).getExecStatus(),
                "FALSE + L3 降级仍落 DEGRADED");
    }
}
