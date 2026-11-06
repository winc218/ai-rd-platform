package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 并发控制：需求级锁（同需求重入 409）/ 活跃计数（超限 429）/ 不同需求不互斥 / 释放后可再获取。
 */
@SpringBootTest
@Transactional
class CodeGenConcurrencyServiceTest {

    @Autowired
    private CodeGenConcurrencyService service;

    @Test
    void lockReentry409AndOverLimit429() {
        int max = service.effectiveMaxConcurrency();
        assertTrue(max >= 1);
        List<CodeGenConcurrencyService.LockHandle> held = new ArrayList<>();
        try {
            // 先持 1 把锁（未达并发上限）→ 同需求重入应 409
            held.add(service.acquire("PLAN2026001", "REQ-PLAN2026001-001"));
            BusinessException conflict = assertThrows(BusinessException.class,
                    () -> service.acquire("PLAN2026001", "REQ-PLAN2026001-001"));
            assertEquals(409, conflict.getCode());

            // 占满并发额度 → 再申请新需求应 429
            for (int i = 2; i <= max; i++) {
                held.add(service.acquire("PLAN2026001", "REQ-PLAN2026001-00" + i));
            }
            BusinessException tooMany = assertThrows(BusinessException.class,
                    () -> service.acquire("PLAN2026001", "REQ-PLAN2026001-OVER"));
            assertEquals(429, tooMany.getCode());

            // 不同需求不互斥：以上均已持锁，未相互阻塞
            assertEquals(max, service.activeCount());
        } finally {
            for (CodeGenConcurrencyService.LockHandle h : held) {
                service.release(h);
            }
        }
        assertEquals(0, service.activeCount(), "释放后活跃计数归零");
    }

    @Test
    void releaseAllowsReacquire() {
        CodeGenConcurrencyService.LockHandle h = service.acquire("PLANX", "REQ-X-1");
        assertTrue(service.isLocked("REQ-X-1"));
        service.release(h);
        assertFalse(service.isLocked("REQ-X-1"));
        // 释放后可再次获取
        CodeGenConcurrencyService.LockHandle h2 = service.acquire("PLANX", "REQ-X-1");
        assertTrue(service.isLocked("REQ-X-1"));
        service.release(h2);
    }
}
