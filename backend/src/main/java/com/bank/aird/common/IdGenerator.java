package com.bank.aird.common;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 应用层雪花 ID 生成器（不依赖库内自增；毫秒时间戳 << 12 | 进程内自增）。
 */
@Component
public class IdGenerator {

    private static final long EPOCH = 1704067200000L; // 2024-01-01
    private final AtomicLong seq = new AtomicLong(0);
    private long lastMillis = -1;

    public synchronized long nextId() {
        long now = System.currentTimeMillis();
        if (now == lastMillis) {
            seq.incrementAndGet();
        } else {
            seq.set(0);
            lastMillis = now;
        }
        return ((now - EPOCH) << 12) | (seq.get() & 0xFFF);
    }
}
