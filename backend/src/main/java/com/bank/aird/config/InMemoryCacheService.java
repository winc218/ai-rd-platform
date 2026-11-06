package com.bank.aird.config;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 本地内存缓存实现（Redis 未配置时的降级方案）。
 */
public class InMemoryCacheService implements CacheService {

    private static final class Entry {
        final String value;
        final Instant expireAt;

        Entry(String value, Instant expireAt) {
            this.value = value;
            this.expireAt = expireAt;
        }
    }

    private final Map<String, Entry> store = new ConcurrentHashMap<>();

    @Override
    public void put(String key, String value, Duration ttl) {
        store.put(key, new Entry(value, Instant.now().plus(ttl)));
    }

    @Override
    public Optional<String> get(String key) {
        Entry entry = store.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (entry.expireAt.isBefore(Instant.now())) {
            store.remove(key);
            return Optional.empty();
        }
        return Optional.of(entry.value);
    }

    @Override
    public void delete(String key) {
        store.remove(key);
    }

    @Override
    public boolean putIfAbsent(String key, String value, Duration ttl) {
        Instant now = Instant.now();
        // 先清理已过期键，再原子占位（ConcurrentHashMap.putIfAbsent 保证仅一个线程成功）。
        Entry existing = store.get(key);
        if (existing != null && existing.expireAt.isBefore(now)) {
            store.remove(key, existing);
        }
        return store.putIfAbsent(key, new Entry(value, now.plus(ttl))) == null;
    }
}
