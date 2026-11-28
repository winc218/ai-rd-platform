package com.bank.aird.service.codegen;

import com.bank.aird.ai.AiGateway;
import com.bank.aird.ai.AiResult;
import com.bank.aird.ai.AiRunMeta;
import com.bank.aird.ai.AiMode;
import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.codegen.FileRetryRequest;
import com.bank.aird.dto.codegen.FileRetryVO;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.entity.CodeGenFile;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenFileRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodegenPublishOutboxRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 服务层（{@code FileLevelRetryService}）：越界丢弃与留痕、三态、失败不改状态、状态白名单、
 * 并发、额度、{@code /retry} 语义不变、取不到上一版就零调用。
 *
 * <p><b>为什么这里用桩 Gateway 而不是配置出来的 Mock 模式</b>：本类每条判据都要<b>精确控制模型
 * 返回了哪些路径、内容是哪一版</b>。{@code OVERREACH} 模式能造出"多返回一个未勾选路径"，
 * 但它选哪个路径取决于库内路径排序，内容也由 Mock 派生——用它写"<b>X 的内容必须是这一版</b>"这类
 * 断言，红的时侯分不清是服务错了还是夹具挪位了。桩 Gateway 让"输入"变成字面量，红的就只可能是被测逻辑。
 * Mock 三模式<b>各自可复现</b>另在 {@code MockGatewayRetryScopeTest} 里单独钉。</p>
 *
 * <h3>每条判据"改坏了会红在哪"</h3>
 * <ul>
 *   <li>把越界处置从"丢弃"改成"静默采纳" → J06 的两条断言同时红（X 的内容变了 + {@code extraDiscarded} 空了）；</li>
 *   <li>去掉留痕 → J06 的"任务行 {@code file_retry_extra_files} 含 X"与"审计 detail 含 X"分别红；</li>
 *   <li>不校验"勾选的都回来了" → J07 报 SUCCESS，{@code result} 断言红；</li>
 *   <li>顺手 {@code markTaskFailed} → J08 的"status 逐字相同"红；</li>
 *   <li>放开状态白名单 → J11 的 409 断言红；</li>
 *   <li>去掉 {@code acquire} → J12 的 409 断言红；</li>
 *   <li>失败/未返回也递增额度 → J13 的 {@code file_retry_round==2} 与"第 4 次不该被拒"同时红；</li>
 *   <li>让 {@code /retry} 顺带调模型 → J15 红；</li>
 *   <li>取不到上一版就整任务重跑 → J19 的"零模型调用"红。</li>
 * </ul>
 */
@SpringBootTest
class FileLevelRetryServiceTest {

    private static final String PATH_A = "src/main/java/com/bank/gen/AlphaService.java";
    private static final String PATH_B = "src/main/java/com/bank/gen/BetaService.java";
    private static final String PATH_C = "src/main/java/com/bank/gen/GammaService.java";
    private static final String PATH_GHOST = "src/main/java/com/bank/gen/DeletedOrRenamed.java";

    private static final String CONTENT_A = "package com.bank.gen;\n\npublic class AlphaService {\n    void a() {}\n}\n";
    private static final String CONTENT_B = "package com.bank.gen;\n\npublic class BetaService {\n    void b() {}\n}\n";
    private static final String CONTENT_C = "package com.bank.gen;\n\npublic class GammaService {\n    void c() {}\n}\n";

    private static final String MODEL = "test-model-deepseek-v4";

    @Autowired
    private FileLevelRetryService service;
    @Autowired
    private GeneratedFileStore store;
    @Autowired
    private CodeGenConcurrencyService concurrencyService;
    @Autowired
    private LocalAgentGenCoordinator localAgentGenCoordinator;
    @Autowired
    private CodeGenFileRepository fileRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private CodegenPublishOutboxRepository outboxRepository;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private IdGenerator idGenerator;

    @MockBean
    private AiGateway aiGateway;

    private FileRetryFixtures fixtures;
    private int originalMaxRounds;

    @BeforeEach
    void setUp() {
        fixtures = new FileRetryFixtures(idGenerator, requirementRepository, userStoryRepository,
                codeGenTaskRepository, store);
        originalMaxRounds = (int) ReflectionTestUtils.getField(service, "maxRounds");
    }

    @AfterEach
    void restoreConfig() {
        // maxRounds 是 @Value 注入的单例字段：不还原会污染同一个 Spring 上下文里的其他用例
        ReflectionTestUtils.setField(service, "maxRounds", originalMaxRounds);
    }

    // ---------- J06 / AC2 ----------
    //
    // AC2 的判据是"丢弃"与"留痕"两件事，**必须分成两个方法**：
    // 合成一个方法时，M1（丢弃→静默采纳）只会让第一句断言变红，JUnit 立刻中断，
    // 于是"留痕那条到底守不守得住"永远观察不到——而评审要的恰恰是"两条都红"。

    @Test
    @DisplayName("J06a 未勾选路径内容真的变了 → 丢弃、不落库（AC2 第①条）")
    void j06aOverreachIsDiscardedAndNeverPersisted() {
        FileRetryFixtures.Seeded seeded = fixtures.task("j06a", CodeGenStatus.GENERATED, threeFiles());
        Map<String, Row> baseline = snapshot(seeded.taskId());
        String newB = CONTENT_B + "\n// 重写 B\n";
        String overreachedA = CONTENT_A + "\n// 模型顺手改了没勾的 A\n";

        modelReturns(entry(PATH_B, newB, "MODIFY"), entry(PATH_A, overreachedA, "MODIFY"));

        FileRetryVO vo = service.retryFiles(seeded.taskId(), 7L, "张开发",
                new FileRetryRequest(List.of(PATH_B), null, "只改 B"));

        Map<String, Row> after = snapshot(seeded.taskId());
        assertRowUnchanged(baseline.get(PATH_A), after.get(PATH_A), "未勾选的 A");
        assertEquals(FileRetryFixtures.sha256Hex(CONTENT_A), after.get(PATH_A).sha256,
                "A 的 sha256 必须还是基线那一版。把越界处置改成'静默采纳(D1)'时这一句先红——"
                        + "而静默采纳的后果是'勾 1 个、产物变 3 个'，且零留痕：事后没人能解释产物为什么变了");
        assertEquals(1, vo.updated(), "只采纳了勾选的 B");
        assertEquals(FileRetryVO.SUCCESS, vo.result());
    }

    @Test
    @DisplayName("J06b 越界丢弃必须三处可见：响应明细 / 任务行 / 审计（AC2 第②条）")
    void j06bOverreachIsVisibleInResponseTaskRowAndAudit() {
        FileRetryFixtures.Seeded seeded = fixtures.task("j06b", CodeGenStatus.GENERATED, threeFiles());
        String newB = CONTENT_B + "\n// 重写 B\n";
        modelReturns(entry(PATH_B, newB, "MODIFY"), entry(PATH_A, CONTENT_A + "\n// 偷改\n", "MODIFY"));

        FileRetryVO vo = service.retryFiles(seeded.taskId(), 7L, "张开发",
                new FileRetryRequest(List.of(PATH_B), null, "只改 B"));

        // ① 响应里点名（只给个数，用户无法决定"要不要把那几个也勾上"）
        assertEquals(List.of(PATH_A), vo.extraDiscarded(),
                "越界路径必须进响应清单。只给个数，用户无法决定'那几个要不要也勾上'");

        // ② 任务行留痕（不是 errorMessage —— 那是"任务失败原因"，写进去会让一个成功的任务显示成失败）
        CodeGenTask reloaded = codeGenTaskRepository.findById(seeded.taskId()).orElseThrow();
        assertNotNull(reloaded.getFileRetryExtraFiles(), "留痕列必须被写过（一条都没有时写空串，不是 NULL）");
        assertTrue(reloaded.getFileRetryExtraFiles().contains(PATH_A),
                "任务行留痕必须含被丢弃的路径：" + reloaded.getFileRetryExtraFiles());
        assertTrue(reloaded.getErrorMessage() == null || reloaded.getErrorMessage().isEmpty(),
                "越界清单绝不能塞进 errorMessage（会让一个成功的任务显示成失败）："
                        + reloaded.getErrorMessage());

        // ③ 审计 detail
        AuditLog audit = latestRetryAudit(seeded.requirementId());
        assertTrue(audit.getDetailJson().contains(PATH_A),
                "审计 detail 必须含被丢弃的路径（一个月后要回答'模型当时还想改什么'）：" + audit.getDetailJson());
        assertTrue(audit.getDetailJson().contains("\"result\":\"" + FileRetryVO.SUCCESS + "\""),
                "审计要记结论，不能只记一句'重做完成'：" + audit.getDetailJson());
    }

    // ---------- J07 / AC17 ----------

    @Test
    @DisplayName("J07 勾 {B,C} 只返回 B'：C 四列不变、missing=[C]、result=PARTIAL、额度按成功计 1 次")
    void j07MissingIsPartialAndNeverReportedAsSuccess() {
        FileRetryFixtures.Seeded seeded = fixtures.task("j07", CodeGenStatus.GENERATED, threeFiles());
        Map<String, Row> baseline = snapshot(seeded.taskId());
        String newB = CONTENT_B + "\n// 重写 B\n";
        modelReturns(entry(PATH_B, newB, "MODIFY"));

        FileRetryVO vo = service.retryFiles(seeded.taskId(), 7L, "张开发",
                new FileRetryRequest(List.of(PATH_B, PATH_C), null, null));

        Map<String, Row> after = snapshot(seeded.taskId());
        assertRowUnchanged(baseline.get(PATH_C), after.get(PATH_C), "模型没返回的 C");
        assertEquals(List.of(PATH_C), vo.missing(),
                "勾了却模型没返回的路径必须点名：U>0 时页面不许出现'重做完成'");
        assertEquals(FileRetryVO.PARTIAL, vo.result(),
                "'未返回'就是 PARTIAL，不看有没有别的路径被更新——只勾 1 个而模型漏了它，也不许说成功");
        assertEquals(1, vo.updated());
        assertEquals(FileRetryVO.SUCCESS, FileRetryVO.resultOf(1, List.of(), false),
                "对照：missing 为空才是 SUCCESS");

        CodeGenTask reloaded = codeGenTaskRepository.findById(seeded.taskId()).orElseThrow();
        assertEquals(1, reloaded.getFileRetryRound(), "B 真的写入了 → 额度 +1（未返回不额外扣）");
        assertEquals(CodeGenStatus.GENERATED, reloaded.getStatus(), "任务状态与调用前逐字相同");
    }

    // ---------- J08 / AC9 ----------

    @Test
    @DisplayName("J08 模型异常：三行四列不变、status 逐字相同（GENERATED 与 FAILED 各跑一次）、额度未增")
    void j08ModelFailureLeavesArtifactsAndStatusUntouched() {
        for (CodeGenStatus statusBefore : List.of(CodeGenStatus.GENERATED, CodeGenStatus.FAILED)) {
            String tag = "j08-" + statusBefore.name();
            FileRetryFixtures.Seeded seeded = fixtures.task(tag, statusBefore, threeFiles());
            Map<String, Row> baseline = snapshot(seeded.taskId());

            // 必须用 doThrow 而不是 when(...).thenThrow(...)：后者会真的调用一次 mock，
            // 第二次循环时上一次的"抛异常"桩会被触发，异常从夹具代码里冒出来——看起来像被测代码漏了 catch
            doThrow(new IllegalStateException("上游 500：模型不可用"))
                    .when(aiGateway).fileResults(any(), any(), any(), any(), anyInt(), anyBoolean());

            assertThrows(IllegalStateException.class,
                    () -> service.retryFiles(seeded.taskId(), 7L, "张开发",
                            new FileRetryRequest(List.of(PATH_B), null, null)),
                    "模型侧异常必须原样上抛，不能吞掉后返回一个看起来正常的结果");

            Map<String, Row> after = snapshot(seeded.taskId());
            assertEquals(baseline.keySet(), after.keySet(), statusBefore + "：行集合变了");
            for (String path : baseline.keySet()) {
                assertRowUnchanged(baseline.get(path), after.get(path), statusBefore + " 失败后 " + path);
            }

            CodeGenTask reloaded = codeGenTaskRepository.findById(seeded.taskId()).orElseThrow();
            assertEquals(statusBefore, reloaded.getStatus(),
                    "重做失败不改任务状态。写成'仍是 GENERATED'在主场景下是错的：路径C 的任务原本就停在 FAILED，"
                            + "正确行为是 FAILED 仍是 FAILED（把它洗白成 GENERATED 会掩盖 push 失败）");
            assertEquals(0, reloaded.getFileRetryRound(), "失败不消耗额度");
            assertNotNull(reloaded.getErrorMessage(), "失败要留原因（只写 errorMessage，不改状态）");
            assertTrue(reloaded.getErrorMessage().contains("500"), reloaded.getErrorMessage());
            assertEquals(0, outboxCount(seeded.taskId()), "重做失败不该产生 outbox 行");
        }
    }

    // ---------- J11 / AC6 ----------

    @Test
    @DisplayName("J11 PUSHED / MR_CREATED / REVIEWING 三态一律 409，产物与 outbox 零变化")
    void j11PushedStatusesAreRejectedWithoutTouchingRows() {
        for (CodeGenStatus status : List.of(CodeGenStatus.PUSHED, CodeGenStatus.MR_CREATED,
                CodeGenStatus.REVIEWING)) {
            FileRetryFixtures.Seeded seeded = fixtures.task("j11-" + status.name(), status, threeFiles());
            Map<String, Row> baseline = snapshot(seeded.taskId());

            BusinessException e = assertThrows(BusinessException.class,
                    () -> service.retryFiles(seeded.taskId(), 7L, "张开发",
                            new FileRetryRequest(List.of(PATH_B), null, null)),
                    status + " 必须被白名单挡下：只改库不重推 → 库里与分支两份真相");

            assertEquals(409, e.getCode(), status + " 的返回码必须是 409");
            String msg = e.getMessage();
            assertTrue(msg.contains("平台不允许只改库不重推"),
                    "文案必须点明'平台不会代你重新推送'这件事，否则用户以为这是个 bug：" + msg);
            assertTrue(msg.contains("两份真相"), "要说清后果：" + msg);
            assertTrue(msg.contains("新建一个代码生成任务"), "必须给出正确的第一条出路：" + msg);
            assertTrue(msg.contains("自行提交"), "必须给出正确的第二条出路：" + msg);

            Map<String, Row> after = snapshot(seeded.taskId());
            for (String path : baseline.keySet()) {
                assertRowUnchanged(baseline.get(path), after.get(path), status + " 被拒后 " + path);
            }
            assertEquals(0, outboxCount(seeded.taskId()), status + "：不该产生 outbox 行");
            assertEquals(0, currentRound(seeded.taskId()), status + "：被拒不该消耗额度");
        }
    }

    // ---------- J12 / AC8 ----------

    @Test
    @DisplayName("J12 同需求已持有生成锁时再来一次 → 409，产物不出现半新半旧")
    void j12SameRequirementConcurrencyIsRejected() {
        FileRetryFixtures.Seeded seeded = fixtures.task("j12", CodeGenStatus.GENERATED, threeFiles());
        Map<String, Row> baseline = snapshot(seeded.taskId());
        com.bank.aird.entity.Requirement requirement =
                requirementRepository.findById(seeded.requirementId()).orElseThrow();
        String reqCode = requirement.getCode();
        String planCode = requirement.getPlanId() == null ? "PLAN" : String.valueOf(requirement.getPlanId());

        CodeGenConcurrencyService.LockHandle held = concurrencyService.acquire(planCode, reqCode);
        try {
            BusinessException e = assertThrows(BusinessException.class,
                    () -> service.retryFiles(seeded.taskId(), 7L, "张开发",
                            new FileRetryRequest(List.of(PATH_B), null, null)),
                    "同需求已有一把生成锁时，第二个请求必须被拒——否则'各拿一份旧版、后写覆盖先写'会丢掉一次修改");
            assertEquals(409, e.getCode(), "同需求重入是 409（超总并发才是 429）");
            verify(aiGateway, never()).fileResults(any(), any(), any(), any(), anyInt(), anyBoolean());
        } finally {
            concurrencyService.release(held);
        }

        Map<String, Row> after = snapshot(seeded.taskId());
        for (String path : baseline.keySet()) {
            assertRowUnchanged(baseline.get(path), after.get(path), "并发被拒后 " + path);
        }
    }

    // ---------- J13 / AC7 ----------

    @Test
    @DisplayName("J13 AC7：连续 3 次失败后成功不被拒；成功 3 次后第 4 次 409 且产物零变化")
    void j13QuotaIsChargedOnlyOnSuccess() {
        ReflectionTestUtils.setField(service, "maxRounds", 3);
        FileRetryFixtures.Seeded seeded = fixtures.task("j13", CodeGenStatus.GENERATED, threeFiles());

        // ① 连续 3 次"模型什么都没给" → 都是失败，额度一分不动
        for (int i = 0; i < 3; i++) {
            modelReturnsNothing();
            FileRetryVO vo = service.retryFiles(seeded.taskId(), 7L, "张开发",
                    new FileRetryRequest(List.of(PATH_B), null, null));
            assertNotEquals(FileRetryVO.SUCCESS, vo.result(), "模型没给东西不许报成功");
            assertEquals(0, currentRound(seeded.taskId()), "第 " + (i + 1) + " 次失败后额度必须仍是 0");
        }

        // ② 第 4 次（成功）不被拒 —— 这一句就是 AC7 的第一半
        modelReturns(entry(PATH_B, CONTENT_B + "\n// 1\n", "MODIFY"));
        service.retryFiles(seeded.taskId(), 7L, "张开发",
                new FileRetryRequest(List.of(PATH_B), null, null));
        assertEquals(1, currentRound(seeded.taskId()), "成功才 +1");

        // ③ 再成功 2 次（额度 3 = 上限）
        modelReturns(entry(PATH_B, CONTENT_B + "\n// 2\n", "MODIFY"));
        service.retryFiles(seeded.taskId(), 7L, "张开发",
                new FileRetryRequest(List.of(PATH_B), null, null));
        modelReturns(entry(PATH_B, CONTENT_B + "\n// 3\n", "MODIFY"));
        service.retryFiles(seeded.taskId(), 7L, "张开发",
                new FileRetryRequest(List.of(PATH_B), null, null));
        assertEquals(3, currentRound(seeded.taskId()));

        // ④ 额度用尽 → 409，文案必须指向「整任务重新生成」
        Map<String, Row> baseline = snapshot(seeded.taskId());
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.retryFiles(seeded.taskId(), 7L, "张开发",
                        new FileRetryRequest(List.of(PATH_B), null, null)));
        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("整任务重新生成"),
                "额度用尽的正确出路是整任务重新生成：" + e.getMessage());
        assertFalse(e.getMessage().contains("稍后再试"),
                "不许写成'稍后再试'——那是把'没额度了'说成'网络慢'，用户会一直点：" + e.getMessage());
        Map<String, Row> after = snapshot(seeded.taskId());
        for (String path : baseline.keySet()) {
            assertRowUnchanged(baseline.get(path), after.get(path), "额度用尽被拒后 " + path);
        }
    }

    @Test
    @DisplayName("J13' N=2,M=1,U=1：2 次成功 + 1 次未返回 → file_retry_round 必须是 2 不是 3")
    void j13MissingRoundIsNotCharged() {
        ReflectionTestUtils.setField(service, "maxRounds", 3);
        FileRetryFixtures.Seeded seeded = fixtures.task("j13b", CodeGenStatus.GENERATED, threeFiles());

        modelReturns(entry(PATH_B, CONTENT_B + "\n// B1\n", "MODIFY"));
        service.retryFiles(seeded.taskId(), 7L, "张开发",
                new FileRetryRequest(List.of(PATH_B), null, null));

        modelReturns(entry(PATH_C, CONTENT_C + "\n// C1\n", "MODIFY"));
        service.retryFiles(seeded.taskId(), 7L, "张开发",
                new FileRetryRequest(List.of(PATH_C), null, null));

        // 第三次：勾 {B,C}，模型什么都没返回 → N=2, M=0/U=2
        modelReturnsNothing();
        FileRetryVO vo = service.retryFiles(seeded.taskId(), 7L, "张开发",
                new FileRetryRequest(List.of(PATH_B, PATH_C), null, null));
        assertEquals(FileRetryVO.PARTIAL, vo.result(), "全部未返回也是 PARTIAL（不是 FAILED：模型返回的是空列表，不是'没给'）");
        assertEquals(2, currentRound(seeded.taskId()),
                "2 次成功 + 1 次未返回 → 额度必须是 2。变成 3 = 把'没返回'也计了额度，"
                        + "用户会被自己无法控制的原因扣光额度");

        // 额度还没用完（2 < 3）→ 第 4 次不该被拒
        modelReturns(entry(PATH_B, CONTENT_B + "\n// B2\n", "MODIFY"));
        FileRetryVO fourth = service.retryFiles(seeded.taskId(), 7L, "张开发",
                new FileRetryRequest(List.of(PATH_B), null, null));
        assertEquals(3, fourth.round(), "第 4 次仍应放行并计到 3");
    }

    @Test
    @DisplayName("J13'' max-rounds=5 时第 4 次通过；max-rounds=0 时功能关闭（不是'不限次'）")
    void j13ConfigDrivesQuota() {
        FileRetryFixtures.Seeded seeded = fixtures.task("j13c", CodeGenStatus.GENERATED, threeFiles());
        ReflectionTestUtils.setField(service, "maxRounds", 5);
        for (int i = 1; i <= 4; i++) {
            modelReturns(entry(PATH_B, CONTENT_B + "\n// v" + i + "\n", "MODIFY"));
            FileRetryVO vo = service.retryFiles(seeded.taskId(), 7L, "张开发",
                    new FileRetryRequest(List.of(PATH_B), null, null));
            assertEquals(i, vo.round(), "max-rounds=5 时第 " + i + " 次必须通过");
        }

        ReflectionTestUtils.setField(service, "maxRounds", 0);
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.retryFiles(seeded.taskId(), 7L, "张开发",
                        new FileRetryRequest(List.of(PATH_B), null, null)));
        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("已关闭"),
                "0 的含义是关闭本功能，不许解释成'不限次'：" + e.getMessage());
    }

    // ---------- J15 / AC12③ ----------

    @Test
    @DisplayName("J15 调 POST /retry 的底层方法：AiClient 零调用、code_gen_file 零变化")
    void j15PublishRetryNeverTouchesTheModel() {
        FileRetryFixtures.Seeded seeded = fixtures.task("j15", CodeGenStatus.FAILED, threeFiles());
        Map<String, Row> baseline = snapshot(seeded.taskId());

        localAgentGenCoordinator.retry(seeded.taskId(), 7L, "张开发");

        verify(aiGateway, never()).fileResults(any(), any(), any(), any(), anyInt(), anyBoolean());
        Map<String, Row> after = snapshot(seeded.taskId());
        for (String path : baseline.keySet()) {
            assertRowUnchanged(baseline.get(path), after.get(path), "/retry 之后 " + path);
        }
        CodeGenTask reloaded = codeGenTaskRepository.findById(seeded.taskId()).orElseThrow();
        assertEquals(0, reloaded.getFileRetryRound(),
                "/retry 只动 retryRound，不许碰 file_retry_round —— 那是两笔账");
    }

    // ---------- J19 / AC14① ----------

    @Test
    @DisplayName("J19 勾选路径在库里没有行 → 409 点名、零模型调用、不退化成整任务重跑")
    void j19UnknownPathIsRejectedBeforeAnyModelCall() {
        FileRetryFixtures.Seeded seeded = fixtures.task("j19", CodeGenStatus.GENERATED, threeFiles());
        Map<String, Row> baseline = snapshot(seeded.taskId());

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.retryFiles(seeded.taskId(), 7L, "张开发",
                        new FileRetryRequest(List.of(PATH_GHOST), null, null)),
                "取不到上一版就必须拒绝执行——不许静默降级成'从头写这几个文件'却仍叫重做");

        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains(PATH_GHOST), "要点名是哪几个路径取不到：" + e.getMessage());
        assertTrue(e.getMessage().contains("整任务重新生成"), "要给出正确出路：" + e.getMessage());
        verify(aiGateway, never()).fileResults(any(), any(), any(), any(), anyInt(), anyBoolean());

        Map<String, Row> after = snapshot(seeded.taskId());
        for (String path : baseline.keySet()) {
            assertRowUnchanged(baseline.get(path), after.get(path), "被拒后 " + path);
        }
        assertEquals(0, currentRound(seeded.taskId()));
    }

    @Test
    @DisplayName("J19' 任务没有已落库产物（空表是默认形态）→ 409 且零模型调用")
    void j19NoArtifactsIsConflictNotSilentRerun() {
        FileRetryFixtures.Seeded seeded = fixtures.task("j19b", CodeGenStatus.GENERATED, List.of());

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.retryFiles(seeded.taskId(), 7L, "张开发",
                        new FileRetryRequest(List.of(PATH_B), null, null)));
        assertEquals(409, e.getCode(), "重做端点对'没有产物'必须是 409（不是 404：任务确实存在）");
        assertTrue(e.getMessage().contains("没有已落库的产物"), e.getMessage());
        verify(aiGateway, never()).fileResults(any(), any(), any(), any(), anyInt(), anyBoolean());
    }

    // ==================== 脚手架 ====================

    private void modelReturns(Map<String, Object>... files) {
        AiRunMeta meta = new AiRunMeta(9_900_002L, AiMode.REAL, MODEL, "code_generate", "3.2.0",
                120L, 1000, 2000, "stop", Instant.now(), null);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(AiResult.of(List.of(files), meta));
    }

    /** 模型"返回了一个空列表"——与"模型调用失败"是两件事（前者 PARTIAL，后者 FAILED）。 */
    private void modelReturnsNothing() {
        AiRunMeta meta = new AiRunMeta(9_900_003L, AiMode.REAL, MODEL, "code_generate", "3.2.0",
                120L, 1000, 2000, "stop", Instant.now(), null);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(AiResult.of(List.of(), meta));
    }

    private Map<String, Object> entry(String path, String content, String changeType) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fileName", path);
        m.put("content", content);
        m.put("changeType", changeType);
        return m;
    }

    private List<PlatformGenCoordinator.GenArtifact> threeFiles() {
        return List.of(
                FileRetryFixtures.artifact(PATH_A, CONTENT_A, "CREATE"),
                FileRetryFixtures.artifact(PATH_B, CONTENT_B, "MODIFY"),
                FileRetryFixtures.artifact(PATH_C, CONTENT_C, "CREATE"));
    }

    private record Row(Long id, String content, String sha256, String changeHint, Instant createdAt) {
    }

    private Map<String, Row> snapshot(Long taskId) {
        Map<String, Row> out = new LinkedHashMap<>();
        for (CodeGenFile row : fileRepository.findByTaskIdOrderByFilePathAsc(taskId)) {
            out.put(row.getFilePath(), new Row(row.getId(), row.getContent(), row.getSha256(),
                    row.getChangeHint(), row.getCreatedAt()));
        }
        return out;
    }

    private void assertRowUnchanged(Row before, Row after, String what) {
        assertNotNull(after, what + "：这一行消失了");
        assertEquals(before.content, after.content, what + "：content 被改了");
        assertEquals(before.sha256, after.sha256, what + "：sha256 被改了");
        assertEquals(before.changeHint, after.changeHint, what + "：change_hint 被改了");
        assertEquals(before.createdAt, after.createdAt, what + "：created_at 被改了");
    }

    private int currentRound(Long taskId) {
        CodeGenTask task = codeGenTaskRepository.findById(taskId).orElseThrow();
        return task.getFileRetryRound() == null ? 0 : task.getFileRetryRound();
    }

    private long outboxCount(Long taskId) {
        return outboxRepository.findAll().stream()
                .filter(o -> taskId.equals(o.getCodeGenTaskId()))
                .count();
    }

    private AuditLog latestRetryAudit(Long requirementId) {
        Optional<AuditLog> audit = auditLogRepository
                .findTopByRequirementIdAndActionOrderByCreatedAtDescIdDesc(requirementId, "CODEGEN_FILE_RETRY");
        return audit.orElseThrow(() -> new AssertionError("重做必须留一条 CODEGEN_FILE_RETRY 审计"));
    }
}
