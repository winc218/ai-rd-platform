package com.bank.aird.service.codegen;

import com.bank.aird.entity.CodegenPublishOutbox;
import com.bank.aird.enums.OutboxState;
import com.bank.aird.enums.OutboxStep;
import com.bank.aird.repository.CodegenPublishOutboxRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * outbox 的语义：把「我要提交什么」变成库里<b>可反复读取的事实</b>，再去做外部调用。
 *
 * <p><b>为什么这里不能用 {@code @Transactional}</b>：{@code open / markSending ...}
 * 走的是 {@code REQUIRES_NEW} 独立事务——那正是 outbox 存在的理由（事务 2 必须先落地，
 * 才能去做事务外的 HTTP）。测试套一层 {@code @Transactional} 的话，内层照样真提交，
 * 数据反过来污染别的用例。所以本类不用 {@code @Transactional}，靠 {@link #cleanup()}
 * 在每条之后删掉自己写入的行。</p>
 */
@SpringBootTest
class PublishOutboxServiceTest {

    private static final long TASK_ID = 990001L;
    private static final long REQ_ID = 990002L;
    private static final long REPO_ID = 990003L;

    @Autowired
    private PublishOutboxService outboxService;
    @Autowired
    private CodegenPublishOutboxRepository outboxRepository;

    @AfterEach
    void cleanup() {
        outboxRepository.findAll().stream()
                .filter(o -> o.getCodeGenTaskId() != null && o.getCodeGenTaskId() >= 990000L
                        && o.getCodeGenTaskId() < 999999L)
                .forEach(outboxRepository::delete);
    }

    private List<PublishOutboxService.OutboxFile> files() {
        return List.of(
                PublishOutboxService.OutboxFile.of("src/main/java/A.java", "class A {}", "create"),
                PublishOutboxService.OutboxFile.of("src/main/java/B.java", "class B {}", "update"));
    }

    private CodegenPublishOutbox open() {
        return outboxService.open(TASK_ID, REQ_ID, REPO_ID, "feature/REQ-1", "main", files());
    }

    // ---------- 事务 1：开单 ----------

    @Test
    void open_落PENDING_且expectedFileSet含内容哈希() {
        CodegenPublishOutbox row = open();

        assertEquals(OutboxState.PENDING, row.getState());
        assertEquals(OutboxStep.BRANCH_READY, row.getStep(),
                "开单时分支还没建，step 应停在 BRANCH_READY 而不是 COMMITTING");
        assertEquals(0, row.getAttempt());
        assertNotNull(row.getExpectedFileSet());

        String json = row.getExpectedFileSet();
        assertTrue(json.contains("contentSha256"),
                "expected_file_set 必须存内容哈希。只存路径的话，远端内容变了也认不出"
                        + "「那次提交是不是我的」，恢复任务就没法认领。实际：" + json);
        assertTrue(json.contains("src/main/java/A.java"), "路径也要留，用于对账：" + json);
        assertEquals(2, countOccurrences(json, "contentSha256"),
                "每个文件一条，不能整体只算一个哈希");
    }

    @Test
    void open_同样内容得到同样哈希_不同内容得到不同哈希() {
        PublishOutboxService.OutboxFile a = PublishOutboxService.OutboxFile.of("P.java", "class P {}", "create");
        PublishOutboxService.OutboxFile b = PublishOutboxService.OutboxFile.of("P.java", "class P {}", "create");
        PublishOutboxService.OutboxFile c = PublishOutboxService.OutboxFile.of("P.java", "class P { int x; }", "create");

        assertEquals(a.contentSha256(), b.contentSha256(), "同路径同内容必须同哈希，恢复任务靠它认领");
        assertNotEquals(a.contentSha256(), c.contentSha256(), "内容变了哈希就必须变");
        assertEquals(64, a.contentSha256().length(), "SHA-256 十六进制是 64 位");
        assertEquals(a.contentSha256().toLowerCase(), a.contentSha256(), "统一小写，避免大小写导致比对失败");
    }

    // ---------- 事务 2：先落地再打网络 ----------

    @Test
    void markSending_置SENDING并加一次尝试() {
        CodegenPublishOutbox row = open();

        outboxService.markSending(row.getId());

        CodegenPublishOutbox reloaded = outboxRepository.findById(row.getId()).orElseThrow();
        assertEquals(OutboxState.SENDING, reloaded.getState(),
                "SENDING 是「已经开始打网络了，但结果不知道」的唯一凭据");
        assertEquals(1, reloaded.getAttempt());
        assertNotNull(reloaded.getLastAttemptAt());
    }

    // ---------- 事务 3：成功 ----------

    @Test
    void markCommitted_写入sha且state为COMMITTED() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());

        outboxService.markCommitted(row.getId(), "abc123def456");

        CodegenPublishOutbox reloaded = outboxRepository.findById(row.getId()).orElseThrow();
        assertEquals(OutboxState.COMMITTED, reloaded.getState());
        assertEquals(OutboxStep.COMMITTED, reloaded.getStep());
        assertEquals("abc123def456", reloaded.getCommitSha());
        assertNull(reloaded.getLastError(), "成功后不该留上次的错误");
    }

    @Test
    void markCommitted_不接受空sha() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());

        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> outboxService.markCommitted(row.getId(), "  "),
                "没有 sha 就不算提交成功——这里放过去，恢复任务会以为「这次已确认」");
    }

    // ---------- 失败分类 ----------

    @Test
    void markFailed_可重试态带下次重试时间() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());

        outboxService.markFailed(row.getId(), OutboxState.FAILED_RETRYABLE, "上游 503");

        CodegenPublishOutbox reloaded = outboxRepository.findById(row.getId()).orElseThrow();
        assertEquals(OutboxState.FAILED_RETRYABLE, reloaded.getState());
        assertEquals("上游 503", reloaded.getLastError());
        assertNotNull(reloaded.getNextRetryAt(), "可重试必须带 next_retry_at，否则恢复任务不知道该等多久");
    }

    @Test
    void markFailed_终态不带下次重试时间() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());

        outboxService.markFailed(row.getId(), OutboxState.FAILED_TERMINAL, "路径非法");

        CodegenPublishOutbox reloaded = outboxRepository.findById(row.getId()).orElseThrow();
        assertEquals(OutboxState.FAILED_TERMINAL, reloaded.getState());
        assertNull(reloaded.getNextRetryAt(),
                "终态排下次重试时间等于承诺一件不会发生的事");
    }

    @Test
    void markFailed_不接受成功态() {
        CodegenPublishOutbox row = open();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> outboxService.markFailed(row.getId(), OutboxState.COMMITTED, "x"),
                "成功要走 markCommitted（它要求 sha），不能从失败入口混进去");
    }

    // ---------- 恢复任务：查找与认领 ----------

    @Test
    void findStale_只返回超过阈值的SENDING() {
        CodegenPublishOutbox stale = open();
        outboxService.markSending(stale.getId());

        // 用「时间戳阈值」表达「超时」，不改系统时钟：阈值放到未来即视为已超时
        List<CodegenPublishOutbox> tooEarly = outboxService.findStale(
                Instant.now().minusSeconds(3600), Instant.now());
        assertTrue(tooEarly.stream().noneMatch(o -> o.getId().equals(stale.getId())),
                "刚写入的不算超时，恢复任务不能抢正在进行的提交");

        List<CodegenPublishOutbox> afterTimeout = outboxService.findStale(
                Instant.now().plusSeconds(3600), Instant.now());
        assertTrue(afterTimeout.stream().anyMatch(o -> o.getId().equals(stale.getId())),
                "超过阈值后必须能被找到，否则卡在 SENDING 的行永远不会有人管");
    }

    @Test
    void findStale_不返回尚未开始的行() {
        CodegenPublishOutbox pending = open();

        List<CodegenPublishOutbox> found = outboxService.findStale(
                Instant.now().plusSeconds(3600), Instant.now());

        assertTrue(found.stream().noneMatch(o -> o.getId().equals(pending.getId())),
                "PENDING 表示还没打过网络，恢复任务不该去猜它的状态");
    }

    // ---------- 可重试失败不是孤岛：必须在到期后被恢复任务捡起来 ----------

    @Test
    void findStale_到期的可重试行必须被返回() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());
        outboxService.markFailed(row.getId(), OutboxState.FAILED_RETRYABLE, "上游 503");

        // 「到期」用未来的 now 表达：next_retry_at 是 30 秒后，把 now 推到一小时后即已到期。
        List<CodegenPublishOutbox> due = outboxService.findStale(
                Instant.now().minusSeconds(3600), Instant.now().plusSeconds(3600));

        assertTrue(due.stream().anyMatch(o -> o.getId().equals(row.getId())),
                "FAILED_RETRYABLE 若不被任何查询返回，这个状态就是孤岛："
                        + "outbox 写着「可重试」，却没有任何东西在重试，一次网络抖就把行永久钉死");
    }

    @Test
    void findStale_未到期的可重试行不返回() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());
        outboxService.markFailed(row.getId(), OutboxState.FAILED_RETRYABLE, "上游 503");

        List<CodegenPublishOutbox> notDue = outboxService.findStale(
                Instant.now().minusSeconds(3600), Instant.now());

        assertTrue(notDue.stream().noneMatch(o -> o.getId().equals(row.getId())),
                "刚算出的 30 秒退避不能被立刻触发，否则退化成无条件重试——"
                        + "而重试一次提交就是一次非幂等的写");
    }

    @Test
    void markNotLanded_保留可重试但不排自动重试时间() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());

        outboxService.markNotLanded(row.getId(), "分支上没有本次提交的任何内容");

        CodegenPublishOutbox reloaded = outboxRepository.findById(row.getId()).orElseThrow();
        assertEquals(OutboxState.FAILED_RETRYABLE, reloaded.getState(),
                "「确认没落地」要让人能重试，所以仍是可重试态");
        assertNull(reloaded.getNextRetryAt(),
                "但不能再排自动回查时间：自动核对已经查过并确认没落地，"
                        + "再查一万次结论都一样，只会把审计表刷满。排一个不会发生的重试，"
                        + "和给终态排重试时间是同一种谎");
        assertTrue(outboxService.findStale(Instant.now().minusSeconds(3600),
                        Instant.now().plusSeconds(3600))
                        .stream().noneMatch(o -> o.getId().equals(row.getId())),
                "人工重试态不得被自动恢复扫描捡走");
    }

    @Test
    void claimForRecovery_第一次成功第二次失败() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());
        int attempt = outboxRepository.findById(row.getId()).orElseThrow().getAttempt();
        // 超时闸门整体放行：这条用例考的是乐观锁，不是排期。挡在闸门外会让「第二次失败」
        // 变成「两次都失败」，那测的就不是锁了。
        Instant gateOpen = Instant.now().plusSeconds(3600);

        assertTrue(outboxService.claimForRecovery(row.getId(), attempt, gateOpen),
                "第一次认领应当成功");
        assertFalse(outboxService.claimForRecovery(row.getId(), attempt, gateOpen),
                "第二次拿同一个 attempt 必须失败——否则两个恢复线程会同时处理同一行");

        assertEquals(attempt + 1, outboxRepository.findById(row.getId()).orElseThrow().getAttempt(),
                "认领成功才加 attempt，失败的认领不能改数据");
    }

    @Test
    void claimForRecovery_不会认领已终态的行() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());
        outboxService.markFailed(row.getId(), OutboxState.FAILED_TERMINAL, "路径非法");
        int attempt = outboxRepository.findById(row.getId()).orElseThrow().getAttempt();

        assertFalse(outboxService.claimForRecovery(row.getId(), attempt,
                        Instant.now().plusSeconds(3600)),
                "终态就是终态：人工核对之前不许再被自动认领");
    }

    @Test
    void claimForManualCheck_不受时间闸门限制_但状态闸门照旧() {
        CodegenPublishOutbox fresh = open();
        outboxService.markSending(fresh.getId());
        int attempt = outboxRepository.findById(fresh.getId()).orElseThrow().getAttempt();

        assertFalse(outboxService.claimForRecovery(fresh.getId(), attempt,
                        Instant.now().minusSeconds(3600)),
                "定时扫描必须等超时阈值：这一行的请求可能刚发出去几十毫秒");
        assertTrue(outboxService.claimForManualCheck(fresh.getId(), attempt),
                "但用户点「核对提交」说的就是「现在查」——被后台退避窗口挡住，"
                        + "最常见的「刚提交完、我怀疑没成功」反而查不了");

        outboxService.markFailed(fresh.getId(), OutboxState.FAILED_TERMINAL, "路径非法");
        int after = outboxRepository.findById(fresh.getId()).orElseThrow().getAttempt();
        assertFalse(outboxService.claimForManualCheck(fresh.getId(), after),
                "人工路径也不许碰终态：两条路径共享同一套状态闸门，松一边就等于两边都松");
    }

    // ---------- MR ----------

    @Test
    void markMrCreated_写MR信息并推进step() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());
        outboxService.markCommitted(row.getId(), "abc123");

        outboxService.markMrCreated(row.getId(), "12", "https://gitlab/mr/12");

        CodegenPublishOutbox reloaded = outboxRepository.findById(row.getId()).orElseThrow();
        assertEquals(OutboxStep.MR_CREATED, reloaded.getStep());
        assertEquals("12", reloaded.getMrIid());
        assertEquals("https://gitlab/mr/12", reloaded.getMrUrl());
    }

    // ---------- MR 阶段：口子二（commit 成功但 MR 没建成） ----------

    @Test
    void markMrPending_只推进step_不改state() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());
        outboxService.markCommitted(row.getId(), "abc123");

        outboxService.markMrPending(row.getId());

        CodegenPublishOutbox reloaded = outboxRepository.findById(row.getId()).orElseThrow();
        assertEquals(OutboxStep.MR_PENDING, reloaded.getStep(),
                "MR 的 HTTP 马上要发出去，step 必须先把「可能已经发出」这件事落进库——"
                        + "否则进程崩在这里，库里只有 COMMITTED，谁也不知道 MR 是不是已经建了");
        assertEquals(OutboxState.COMMITTED, reloaded.getState(),
                "state 表达的是「代码已进仓」这个事实，建 MR 的成败不改变它");
    }

    @Test
    void markMrPending_提交未确认时不许调用() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());

        assertThrows(IllegalStateException.class, () -> outboxService.markMrPending(row.getId()),
                "代码都还没确认进仓就进 MR 阶段，只能是调用顺序错了；"
                        + "静默改数据会把「这次到底做到哪一步」又变成猜的");
    }

    @Test
    void markMrPending_MR已建不许回退() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());
        outboxService.markCommitted(row.getId(), "abc123");
        outboxService.markMrCreated(row.getId(), "12", "https://gitlab/mr/12");

        assertThrows(IllegalStateException.class, () -> outboxService.markMrPending(row.getId()),
                "step 单向前进，回退会让「MR 到底建没建」重新变得不可知");
    }

    @Test
    void claimMrRecovery_只认领已提交且MR未建的行() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());
        outboxService.markCommitted(row.getId(), "abc123");
        int attempt = outboxRepository.findById(row.getId()).orElseThrow().getAttempt();

        assertTrue(outboxService.claimMrRecovery(row.getId(), attempt), "第一次认领应当成功");
        assertFalse(outboxService.claimMrRecovery(row.getId(), attempt),
                "同一个 attempt 的第二次认领必须失败，否则两个线程会同时去补建 MR");
    }

    @Test
    void claimMrRecovery_不认领MR已建的行() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());
        outboxService.markCommitted(row.getId(), "abc123");
        outboxService.markMrCreated(row.getId(), "12", "https://gitlab/mr/12");
        int attempt = outboxRepository.findById(row.getId()).orElseThrow().getAttempt();

        assertFalse(outboxService.claimMrRecovery(row.getId(), attempt),
                "MR 已建的行一步都没落下，再补建一次只会往仓库里灌重复 MR");
    }

    @Test
    void claimMrRecovery_不认领提交未确认的行() {
        CodegenPublishOutbox row = open();
        outboxService.markSending(row.getId());
        int attempt = outboxRepository.findById(row.getId()).orElseThrow().getAttempt();

        assertFalse(outboxService.claimMrRecovery(row.getId(), attempt),
                "提交还没确认的行属于回查路径，不能走补建 MR：代码可能压根没进去");
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }
}
