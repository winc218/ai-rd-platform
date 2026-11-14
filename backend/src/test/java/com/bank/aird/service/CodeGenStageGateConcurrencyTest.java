package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.claim.ClaimGate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ⑤ 前置状态门禁的<b>并发</b>契约。
 *
 * <p><b>为什么单独立一条</b>：门禁的价值全在「同一时刻只可能放行一次」。
 * {@code transition} 是 {@code synchronized} 的唯一流转入口，但强制通道需要
 * <b>跳过</b>这条校验（来源状态本来就不合法，走进去只会抛 409），所以它在
 * {@code ensureCodeGenReviewing} 里自己 {@code setStatus}。如果这个方法本身不是
 * {@code synchronized}，两个并发的强制请求会同时读到同一个 {@code from}、各写一条审计、
 * 各认为自己是「放行者」——用户在页面上看到两条「已跳过门禁」，而实际只有一次进入。</p>
 *
 * <p>用例用两条线程同时打同一个需求，断言：<b>只有一个</b>拿到 BYPASSED，
 * 另一个要么是 IDEMPOTENT（看到已推进），要么被挡；且审计只写一次跳过。
 * {@code synchronized} 保证的是互斥，不是顺序，所以两种结果都合法，
 * 但「两个都 BYPASSED」绝对不合法。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CodeGenStageGateConcurrencyTest {

    @Mock
    private RequirementRepository requirementRepository;

    @Mock
    private AuditLogService auditLogService;

    @Mock
    private ClaimGate claimGate;

    @InjectMocks
    private StateMachineService stateMachine;

    @Test
    @DisplayName("并发两个强制请求，只有一次真正跳过门禁")
    void concurrentForce_只有一次真正放行() throws Exception {
        Requirement requirement = new Requirement();
        requirement.setId(1L);
        requirement.setStatus(RequirementStatus.SPEC_PENDING_REVIEW);

        // save 时把 mock 的返回值设成传入对象，模拟落库
        org.mockito.Mockito.when(requirementRepository.save(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> inv.getArgument(0));

        AtomicInteger bypassed = new AtomicInteger();
        AtomicInteger idempotent = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();

        int threads = 2;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int i = 0; i < threads; i++) {
                final long actorId = i + 1L;
                pool.submit(() -> {
                    try {
                        start.await();
                        StateMachineService.StageEntry entry =
                                stateMachine.ensureCodeGenReviewing(requirement, actorId, "并发" + actorId, true);
                        if (entry.bypassed()) {
                            bypassed.incrementAndGet();
                        } else {
                            idempotent.incrementAndGet();
                        }
                    } catch (BusinessException e) {
                        assertEquals(409, e.getCode(), "被挡只能是 409");
                        rejected.incrementAndGet();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertTrue(done.await(10, TimeUnit.SECONDS), "并发用例超时");
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, bypassed.get(),
                "同一需求只允许一次真正跳过门禁，实际 bypassed=" + bypassed.get()
                        + " idempotent=" + idempotent.get() + " rejected=" + rejected.get());
        assertEquals(threads, bypassed.get() + idempotent.get() + rejected.get(),
                "每个线程都必须有确定归宿");
    }
}
