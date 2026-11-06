package com.bank.aird.config;

import java.time.Duration;
import java.util.Optional;

/**
 * 缓存抽象：Redis 未配置时降级为本地内存缓存。
 */
public interface CacheService {

    void put(String key, String value, Duration ttl);

    Optional<String> get(String key);

    void delete(String key);

    /**
     * 原子「设置当且仅当不存在」（等价 Redis {@code SETNX} + TTL）。
     *
     * <p>用于并发抢锁：多线程/多实例中仅<b>一个</b>调用者能拿到锁（返回 {@code true}），其余返回
     * {@code false}；保证临界区（如催办实际发送）只被执行一次（P2-3）。</p>
     *
     * @param key   锁键
     * @param value 锁值
     * @param ttl   过期时间
     * @return 是否成功获取（true=本次抢到锁；false=锁已被占用）
     */
    boolean putIfAbsent(String key, String value, Duration ttl);
}
