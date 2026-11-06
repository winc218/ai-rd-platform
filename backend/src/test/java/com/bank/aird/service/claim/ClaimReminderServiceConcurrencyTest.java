package com.bank.aird.service.claim;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.CacheService;
import com.bank.aird.config.ClaimConfig;
import com.bank.aird.config.InMemoryCacheService;
import com.bank.aird.entity.ClaimRemindRecord;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.repository.ClaimRemindRecordRepository;
import com.bank.aird.repository.CodeClaimRecordRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.identity.IdentityUnresolvedException;
import com.bank.aird.service.identity.RepoLeaderService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 催办并发兜底（P2-3）：多线程并发调度同一任务同一轮次，凭 SETNX 原子抢锁 →
 * 仅一个线程抢到锁并实际发送，其余直接跳过；断言<b>只发送一次</b>。
 */
class ClaimReminderServiceConcurrencyTest {

    @Test
    void concurrentAutoRemindSendsOncePerRound() throws Exception {
        CodeGenTaskRepository taskRepo = mock(CodeGenTaskRepository.class);
        CodeClaimRecordRepository claimRepo = mock(CodeClaimRecordRepository.class);
        ClaimRemindRecordRepository remindRepo = mock(ClaimRemindRecordRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        RepoLeaderService leaderService = mock(RepoLeaderService.class);
        ClaimConfig config = mock(ClaimConfig.class);
        AuditLogService audit = mock(AuditLogService.class);
        IdGenerator idGen = mock(IdGenerator.class);

        CodeGenTask task = new CodeGenTask();
        task.setId(1L);
        task.setRequirementId(2L);
        task.setRepoId(3L);
        task.setClaimStatus(ClaimStatus.WAIT_APPROVE);
        task.setApproveWaitingSince(Instant.now().minus(3, ChronoUnit.DAYS));

        when(taskRepo.findById(1L)).thenReturn(Optional.of(task));
        when(config.channelList()).thenReturn(List.of("IN_APP"));
        when(config.isCcAdmin()).thenReturn(false);
        when(config.remindThresholdMs()).thenReturn(2L * 86_400_000L);
        when(config.remindIntervalMs()).thenReturn(86_400_000L);
        when(leaderService.resolve(anyLong(), anyLong()))
                .thenThrow(new IdentityUnresolvedException("无牵头人"));
        when(remindRepo.existsByDedupKey(anyString())).thenReturn(false);
        when(remindRepo.saveAndFlush(any(ClaimRemindRecord.class))).thenAnswer(inv -> inv.getArgument(0));
        when(claimRepo.findByCodeGenTaskId(anyLong())).thenReturn(Optional.empty());
        when(idGen.nextId()).thenReturn(100L);

        // 真实内存缓存：putIfAbsent = ConcurrentHashMap 原子占位（等价 SETNX）
        CacheService cache = new InMemoryCacheService();

        AtomicInteger sends = new AtomicInteger();
        ClaimNotifier notifier = (channel, uid, ctx) -> {
            sends.incrementAndGet();
            return true;
        };

        ClaimReminderService service = new ClaimReminderService(taskRepo, claimRepo, remindRepo,
                userRepo, leaderService, notifier, config, cache, audit, idGen);

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                service.remindAuto(1L);
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(5, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals(1, sends.get(), "并发下单任务单轮次只应发送一次（P2-3）");
    }
}
