package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.codegen.CodeGenTaskVO;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodegenPublishOutbox;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.OutboxState;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodegenPublishOutboxRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「重试」按钮不许绕过发布失败分类：{@code FAILED_TERMINAL} 的任务点一下不能又烧一轮模型 token。
 *
 * <p><b>为什么需要这个类</b>：发布失败有两套处置，各自都对，但彼此不知道对方存在。</p>
 *
 * <ul>
 *   <li><b>自动侧</b>（{@code PublishOutboxService} 的重试排期）：只给 {@code FAILED_RETRYABLE}
 *       算 {@code next_retry_at}，{@code FAILED_TERMINAL} 永不重排——因为
 *       {@code PlatformGenCoordinator#classifyPublishFailure} 已经把 401/403/400/404/409
 *       判成「重试一百次也还是同一个结果」。</li>
 *   <li><b>人工侧</b>（{@code LocalAgentGenCoordinator#retry}）：<b>一行状态校验都没有</b>。
 *       它把 {@code MODE_SELECTED} 一设，任务就重新走生成链——对用户那句话是「重试提交」，
 *       实际效果是「再烧一次模型、再把同一批文件重新生成一遍」，然后在上游撞同一堵 401 墙。</li>
 * </ul>
 *
 * <p>所以本类的判据<b>不是「VO 多了个字段」，而是「401 撞墙的任务点重试会被拦住」</b>。
 * 断言钉在行为上：调用 {@code retry} 之后任务的 <b>status 与 retryRound 都没变</b>——
 * 只看「抛了异常」是不够的，一个先改状态再抛异常的实现在那上面也能过。</p>
 *
 * <p>第三档「判断不了」算哪一档是<b>产品决策</b>，本类只钉能证明的两档
 * （{@code RETRYABLE} / {@code TERMINAL}），{@code UNKNOWN} 一律保持现状行为并单独列出。</p>
 */
@SpringBootTest
class RetryGateRejectsTerminalTest {

    private static final long ID_BASE = 890000L;
    private static final long ID_SPAN = 9_000L;
    private static final AtomicLong SEQ = new AtomicLong();

    @Autowired
    private LocalAgentGenCoordinator coordinator;
    @Autowired
    private PublishOutboxService outboxService;
    @Autowired
    private CodegenPublishOutboxRepository outboxRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RepoService repoService;
    @Autowired
    private IdGenerator idGenerator;

    private final List<Long> createdRepos = new ArrayList<>();

    @BeforeEach
    void setUp() {
        cleanup();
    }

    @AfterEach
    void tearDown() {
        cleanup();
    }

    private void cleanup() {
        outboxRepository.findAll().stream()
                .filter(o -> o.getRequirementId() != null && o.getRequirementId() >= ID_BASE
                        && o.getRequirementId() < ID_BASE + ID_SPAN)
                .forEach(outboxRepository::delete);
        codeGenTaskRepository.findAll().stream()
                .filter(t -> t.getRequirementId() != null && t.getRequirementId() >= ID_BASE
                        && t.getRequirementId() < ID_BASE + ID_SPAN)
                .forEach(codeGenTaskRepository::delete);
        requirementRepository.findAll().stream()
                .filter(r -> r.getId() != null && r.getId() >= ID_BASE && r.getId() < ID_BASE + ID_SPAN)
                .forEach(requirementRepository::delete);
        for (Long repoId : createdRepos) {
            repoRepository.findById(repoId).ifPresent(repoRepository::delete);
        }
        createdRepos.clear();
    }

    // ---------- 脚手架 ----------

    /** 一个发布失败留下的现场：任务已 FAILED，outbox 停在某个分类状态。 */
    private record Fixture(Requirement requirement, CodeGenTask task, Long outboxId) {
    }

    /**
     * 造一条「发布失败过」的任务。
     *
     * @param state {@code null} 表示<b>没有 outbox 行</b>（不是失败分类，是根本没有这条记录）
     */
    private Fixture fixture(CodeGenMode mode, OutboxState state) {
        long id = ID_BASE + SEQ.incrementAndGet();
        User dev = userRepository.findByUsername("dev").orElseThrow();

        Requirement req = new Requirement();
        req.setId(id);
        req.setCode("REQ-RETRY-" + id);
        req.setTitle("重试门禁需求");
        req.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        req.setCreatedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        requirementRepository.save(req);

        var repo = repoService.create(new RepoCreateRequest("重试门禁仓库" + id, "retry" + id,
                "http://gitlab.intra/x/retry.git", null, "main", "职责", "Java17",
                RepoType.BACKEND, "TOKEN", null, dev.getId()));
        createdRepos.add(repo.getId());

        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(req.getId());
        task.setRepoId(repo.getId());
        task.setMode(mode);
        task.setBranchName("feature/" + req.getCode());
        task.setRetryRound(0);
        task.setErrorMessage("401 Unauthorized");
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        codeGenTaskRepository.save(task);

        Long outboxId = null;
        if (state != null) {
            CodegenPublishOutbox outbox = outboxService.open(task.getId(), req.getId(), repo.getId(),
                    task.getBranchName(), "main",
                    List.of(PublishOutboxService.OutboxFile.of(
                            "src/main/java/A.java", "class A {}", "create")));
            outboxService.markSending(outbox.getId());
            outboxService.markFailed(outbox.getId(), state, "401 Unauthorized");
            outboxId = outbox.getId();
        }
        // 任务状态必须在这一步之后才落：生产上 PlatformGenCoordinator:299-305 就是这么走的——
        // markSending 会把任务推进到 COMMIT_UNCONFIRMED（「可能已经提交了」），提交抛错后
        // 才按分类决定落点。FAILED_TERMINAL 的 commitMayHaveLanded() 为 false，所以落 FAILED。
        // 先设 FAILED 再 open/markSending 会被后者覆盖成 COMMIT_UNCONFIRMED——
        // 那样断言的基线就不是生产真实终态，测的会是我造错的现场而不是门禁。
        CodeGenTask failed = codeGenTaskRepository.findById(task.getId()).orElseThrow();
        failed.setStatus(CodeGenStatus.FAILED);
        failed.setUpdatedAt(Instant.now());
        codeGenTaskRepository.save(failed);
        return new Fixture(req, failed, outboxId);
    }

    private CodeGenTask reload(CodeGenTask t) {
        return codeGenTaskRepository.findById(t.getId()).orElseThrow();
    }

    // ---------- 一、门禁：TERMINAL 必须被拒 ----------

    @Test
    @DisplayName("G1 401 撞墙（FAILED_TERMINAL）的任务点「重试」必须被拒，且不留任何状态副作用")
    void retryRejectsTerminalTaskWithoutSideEffects() {
        Fixture f = fixture(CodeGenMode.PLATFORM, OutboxState.FAILED_TERMINAL);
        User dev = userRepository.findByUsername("dev").orElseThrow();

        BusinessException ex = assertThrows(BusinessException.class,
                () -> coordinator.retry(f.task().getId(), dev.getId(), dev.getName()),
                "FAILED_TERMINAL 是「重试一百次也还是同一个结果」的分类，人工入口不能绕过它——"
                        + "否则用户点一次「重试提交」，就把一条注定失败的发布复位成「还能继续走」的样子");

        // 错误必须是可读的拒绝，不是 500。前端要把这句话显示给用户。
        assertTrue(ex.getCode() >= 400 && ex.getCode() < 500,
                "拒绝要让用户看懂并知道该去改什么，实际 code=" + ex.getCode());
        assertTrue(ex.getMessage() != null && !ex.getMessage().isBlank(),
                "没有原因的拒绝等于让用户瞎试");

        CodeGenTask after = reload(f.task());
        // 三条分开断言：只看「抛了异常」不够——先改状态再抛异常的实现在那上面也能过，
        // 而那种实现已经把任务复位成「还能继续走」的样子了。
        assertEquals(CodeGenStatus.FAILED, after.getStatus(),
                "状态必须原封不动。变成 MODE_SELECTED 说明实现是「先复位再判断」，"
                        + "那正是这道门禁要拦的事（注：MODE_SELECTED 本身不会触发重新生成，"
                        + "但它会让一条注定失败的发布看起来还能继续走）");
        assertEquals(0, after.getRetryRound(),
                "轮次不能涨：涨了说明实现先进入了放行分支才判断门禁");
    }

    @Test
    @DisplayName("G2 反面控制：可重试分类（FAILED_RETRYABLE）必须放行，门禁不能变成一律拒绝")
    void retryStillWorksForRetryableTask() {
        Fixture f = fixture(CodeGenMode.PLATFORM, OutboxState.FAILED_RETRYABLE);
        User dev = userRepository.findByUsername("dev").orElseThrow();

        CodeGenTask after = coordinator.retry(f.task().getId(), dev.getId(), dev.getName());

        // G1 只断言「抛异常」时，一个无条件抛异常的实现在 G1 上也能过。
        // 这一条是它的对照：证明门禁读的是分类，不是「有 outbox 就拒」或「一律拒」。
        assertEquals(CodeGenStatus.MODE_SELECTED, after.getStatus(),
                "5xx/429 是「这次没成，下次可能成」，必须放行");
        assertEquals(1, after.getRetryRound(), "放行路径的轮次要正常 +1");
    }

    @Test
    @DisplayName("G3 模式B 同样受门禁约束：不能靠 mode 分支绕过")
    void retryGateAppliesToLocalModeToo() {
        Fixture f = fixture(CodeGenMode.LOCAL, OutboxState.FAILED_TERMINAL);
        User dev = userRepository.findByUsername("dev").orElseThrow();

        assertThrows(BusinessException.class,
                () -> coordinator.retry(f.task().getId(), dev.getId(), dev.getName()),
                "门禁写在 mode 分支之外：模式B 置 WAIT_REGISTER 会真的把任务推回一条可继续的链路"
                        + "（registry → WAIT_MANUAL_CONFIRM → VERIFYING），终态不能用 mode 分支绕过去");

        CodeGenTask after = reload(f.task());
        assertEquals(CodeGenStatus.FAILED, after.getStatus());
        assertEquals(Boolean.FALSE, after.getGitlabVerified(),
                "重试会把 gitlabVerified 清成 false；被拒时这个标记也不能被抹掉");
    }

    // ---------- 二、第三档：判断不了，保持现状并登记为待产品确认 ----------

    @Test
    @DisplayName("G4 没有 outbox 行 = 判断不了，今天保持放行（现状不变），口径待产品确认")
    void retryWithoutOutboxKeepsTodaysBehaviour() {
        Fixture f = fixture(CodeGenMode.PLATFORM, null);
        User dev = userRepository.findByUsername("dev").orElseThrow();

        CodeGenTask after = coordinator.retry(f.task().getId(), dev.getId(), dev.getName());

        // 这条不是在给「判断不了」定规格，是把当前行为钉住：改口径时必须先改这条测试，
        // 于是 patch 里会出现一行解释，而不是一次静默的行为改变。
        //
        // 【放行这条的真实代价，改口径的人必须先读这一段】
        // 【更正 2026-11-21：下面这段原稿说「放行 = 重新生成 + 一次模型调用」，那句话是错的，
        //   已在同批修正。本方法不产生任何模型调用，实测见 LocalAgentGenCoordinator#retry 的 javadoc。】
        // 放行这条的真实代价是「一次没有正文的复位」，分两边看：
        //   1. 模式A：状态被设成 MODE_SELECTED、retryRound+1，而这两者今天都无人读取
        //      （后端全仓没有任何一处读 MODE_SELECTED；GENERATING 没有任何赋值点；
        //       retryRound 的唯一读点在 generateArtifacts，而那条路只从 runOne 进、
        //       每笔新任务 retryRound 都从 0 开始）。结果是用户点完看到「模式已选择」，
        //       然后就停在那里——不花钱，但也没有下一步。
        //   2. 模式B：置 WAIT_REGISTER 是有效的，registry() 会从它出发继续走，
        //       所以模式B 这条放行是真的把任务推回了一条可继续的链路。
        // 所以「判断不了」不是「安全」的同义词——它只是今天没有口径可依；
        // 但对模式A 来说，它也不再是「每点一次花一次钱」，那样的说法不成立。
        //
        // 产品给了口径之后要改的就是这条断言；改它的人必须清楚自己在放开（或收紧）什么：
        //   - 若改成「判断不了就拦」：用户点重试会被拒，得先自己去看 outbox 为什么没有行；
        //   - 若维持放行：模式A 的用户会得到一个不会自己继续的「模式已选择」，
        //     界面文案不该暗示「平台会接着跑」。
        assertEquals(CodeGenStatus.MODE_SELECTED, after.getStatus(),
                "没有 outbox 行（例如从未走到发布环节就失败了）不属于任何一种失败分类，"
                        + "今天仍放行；这条放行的后果是「任务被复位成 MODE_SELECTED，"
                        + "而模式A 没有任何东西会读这个状态」，不是无关紧要的默认值，"
                        + "也不是「重新生成 + 一次模型调用」（该说法已于 2026-11-21 实测更正）。"
                        + "若产品决定改为「判断不了就拦」，改这条断言并在提交信息里写明放开了什么、收紧了什么");
    }

    // ---------- 三、VO 侧：三态必须能到达界面 ----------

    @Test
    @DisplayName("V1 retryableState 是 String 三态，不是 boolean：boolean 表达不了「不知道」")
    void retryableStateIsTriStateString() throws Exception {
        java.lang.reflect.RecordComponent comp = java.util.Arrays
                .stream(CodeGenTaskVO.class.getRecordComponents())
                .filter(c -> c.getName().equals("retryableState"))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "CodeGenTaskVO 没有 retryableState 字段——"
                                + "前端 CodegenCommitStatusCard.tsx:51 读的 task.retryable 恒 undefined，"
                                + "于是「重试提交」按钮永远画得出来"));
        assertEquals(String.class, comp.getType(),
                "必须是三态字符串。boolean 只能表达「能重试/不能重试」，"
                        + "而「没查过」和「查过、真没有记录」是两件事");
    }

    @Test
    @DisplayName("V2 分类映射：FAILED_RETRYABLE→RETRYABLE，FAILED_TERMINAL→TERMINAL，无记录→UNKNOWN")
    void retryableStateFollowsOutboxClassification() {
        Fixture retryable = fixture(CodeGenMode.PLATFORM, OutboxState.FAILED_RETRYABLE);
        Fixture terminal = fixture(CodeGenMode.PLATFORM, OutboxState.FAILED_TERMINAL);
        Fixture absent = fixture(CodeGenMode.PLATFORM, null);

        assertEquals("RETRYABLE",
                CodeGenRetryability.stateOf(outboxService.findByTaskId(retryable.task().getId())
                        .map(CodegenPublishOutbox::getState).orElse(null)));
        assertEquals("TERMINAL",
                CodeGenRetryability.stateOf(outboxService.findByTaskId(terminal.task().getId())
                        .map(CodegenPublishOutbox::getState).orElse(null)));
        assertEquals("UNKNOWN",
                CodeGenRetryability.stateOf(outboxService.findByTaskId(absent.task().getId())
                        .map(CodegenPublishOutbox::getState).orElse(null)));
    }

    @Test
    @DisplayName("V3 「没查」不等于「查过、真没有」：三参工厂给 null 时结果必须是 null，不是 UNKNOWN")
    void uncheckedIsNullNotUnknown() {
        Fixture f = fixture(CodeGenMode.PLATFORM, null);

        CodeGenTaskVO unchecked = CodeGenTaskVO.of(f.task(), "仓库名");
        CodeGenTaskVO checkedNone = CodeGenTaskVO.of(f.task(), "仓库名", "UNKNOWN");

        // 这两行是这个字段存在的全部理由。若把 of(task, repo) 实现成「默认 UNKNOWN」，
        // 那么「调用方忘了查」与「查过、确实没有 outbox」在界面上一模一样——
        // 而这正是今天在治的那条病：把一个算不出来的值伪造成一个算得出来的值。
        assertNull(unchecked.retryableState(),
                "没查就是 null：null 表示「这一层没提供这个事实」，不是「查过，结论是不知道」");
        assertEquals("UNKNOWN", checkedNone.retryableState(),
                "查过、确实没有 outbox 行，才是 UNKNOWN");
        assertNotEquals(unchecked.retryableState(), checkedNone.retryableState(),
                "两者一旦相等，这个字段就退化成一个假的默认值");
    }

    @Test
    @DisplayName("V4 接口真的查了：controller 吐出的 VO 上 TERMINAL 是 TERMINAL，没有记录是 UNKNOWN（不是 null）")
    void controllerToVoActuallyQueriesOutbox() throws Exception {
        Fixture terminal = fixture(CodeGenMode.PLATFORM, OutboxState.FAILED_TERMINAL);
        Fixture absent = fixture(CodeGenMode.PLATFORM, null);

        // 不用 @Autowired 那个 controller：@PreAuthorize 让它成了 CGLIB 代理，而 toVO 是 private，
        // 反射打到的是代理实例——它继承到的字段全是 null，于是 NPE 报在 repoRepository 上。
        // 这里直接 new 一个真实例，喂 mock 依赖，测的是 toVO 本身而不是 Spring 的代理装配。
        com.bank.aird.controller.CodeGenController controller =
                new com.bank.aird.controller.CodeGenController(
                        org.mockito.Mockito.mock(PlatformGenCoordinator.class),
                        org.mockito.Mockito.mock(LocalAgentGenCoordinator.class),
                        org.mockito.Mockito.mock(CodeGenModeResolver.class),
                        codeGenTaskRepository,
                        repoRepository,
                        org.mockito.Mockito.mock(PublishRecoveryJob.class),
                        org.mockito.Mockito.mock(ArtifactRejectionService.class),
                        outboxService,
                        org.mockito.Mockito.mock(PatchBundleService.class),
                        // P0-2 起 toVO 的 patchBundleAvailable 从 FileLevelRetryService.filesAvailable
                        // 派生（与"能不能按文件重做"同源），构造签名多一个依赖。
                        // 本例只断言 retryableState，产物可用性用 mock 的默认 false 即可。
                        org.mockito.Mockito.mock(FileLevelRetryService.class),
                        // P0-1 起 controller 多了一个改动计划的入口；本用例只测 toVO，用 mock 够了。
                        org.mockito.Mockito.mock(ChangePlanService.class),
                        // P0-3 起多了一个 MR 评审意见的入口（两个只读端点）；本例只断言 retryableState。
                        org.mockito.Mockito.mock(com.bank.aird.service.MrReviewNoteService.class),
                        // V52 起多了一个产物归属校验用的 RbacService；本例只断言 retryableState。
                        org.mockito.Mockito.mock(com.bank.aird.service.RbacService.class));
        java.lang.reflect.Method toVo = com.bank.aird.controller.CodeGenController.class
                .getDeclaredMethod("toVO", CodeGenTask.class);
        toVo.setAccessible(true);

        CodeGenTaskVO terminalVo = (CodeGenTaskVO) toVo.invoke(controller, terminal.task());
        CodeGenTaskVO absentVo = (CodeGenTaskVO) toVo.invoke(controller, absent.task());

        // V1~V3 全部只碰 VO 类本身：字段在、映射对、null 与 UNKNOWN 分得开。
        // 这几条一起绿，仍然可以是「值算得出来但没人接上线」——正是这一整轮在治的第四种形态。
        // 只有走一遍真实装配路径，才能证明接口上真的有这个事实。
        assertEquals("TERMINAL", terminalVo.retryableState(),
                "接口上必须是 TERMINAL：前端据此把「重试提交」按钮画成不可用");
        assertEquals("UNKNOWN", absentVo.retryableState(),
                "controller 查了、确实没有 outbox 行 → UNKNOWN。若是 null，说明它根本没调三参工厂，"
                        + "字段就只是个摆设");
    }
}
