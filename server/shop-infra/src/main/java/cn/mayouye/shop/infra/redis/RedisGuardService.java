package cn.mayouye.shop.infra.redis;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * Redis 轻量防护与冷却服务（ADR-02 / ADR-08）：
 * 1. 承载非权威状态：接口限流、5 秒主动查单冷却（pay:sync:cd:{paymentNo}）、6 位找回验证码（IP/邮箱小时限流 + 60s 冷却 + Lua 原子消费 + 5 次失败锁定）；
 * 2. Redis 不可用或本机显式关闭时自动降级到本地内存 TTL Map，确保核心交易与测试不雪崩。
 */
@Service
public class RedisGuardService {

    private static final Logger log = LoggerFactory.getLogger(RedisGuardService.class);

    /**
     * Lua 原子校验并一次性消费验证码：
     * - 返回 1：匹配且已原子删除（并发多请求仅 1 路成功）；
     * - 返回 0：键存在但验证码不匹配（保留供重试直至过期或锁定）；
     * - 返回 -1：键不存在或已过期。
     */
    private static final DefaultRedisScript<Long> CONSUME_CODE_SCRIPT = new DefaultRedisScript<>(
            "local val = redis.call('GET', KEYS[1]); "
                    + "if not val then return -1 end; "
                    + "if val == ARGV[1] then redis.call('DEL', KEYS[1]); return 1 end; "
                    + "return 0;",
            Long.class);

    /**
     * Lua 原子校验并一次性消费下单验证码，同时支持同一 Idempotency-Key 的瞬时并发重放（如双击提交）：
     * - 返回剩余 TTL 秒数（>0）：首次命中并原子删除验证码；
     * - 返回 -2：验证码已被同一 idempotencyKey 的并发请求消费；
     * - 返回 0：不匹配、已过期或已被其他 idempotencyKey 消费。
     */
    private static final DefaultRedisScript<Long> CONSUME_CHECKOUT_CODE_SCRIPT = new DefaultRedisScript<>(
            "local val = redis.call('GET', KEYS[1]); "
                    + "if val and val == ARGV[1] then "
                    + "  local ttl = redis.call('TTL', KEYS[1]); "
                    + "  redis.call('DEL', KEYS[1]); "
                    + "  if ARGV[2] and ARGV[2] ~= '' then "
                    + "    redis.call('SET', KEYS[2], ARGV[2], 'EX', 30); "
                    + "  end; "
                    + "  if ttl < 1 then ttl = 1 end; "
                    + "  return ttl; "
                    + "end; "
                    + "if ARGV[2] and ARGV[2] ~= '' then "
                    + "  local owner = redis.call('GET', KEYS[2]); "
                    + "  if owner and owner == ARGV[2] then return -2 end; "
                    + "end; "
                    + "return 0;",
            Long.class);

    private static final DefaultRedisScript<Long> RESTORE_CHECKOUT_CODE_SCRIPT = new DefaultRedisScript<>(
            "if ARGV[3] ~= '' and redis.call('GET', KEYS[2]) == ARGV[3] then redis.call('DEL', KEYS[2]); end; "
                    + "if redis.call('EXISTS', KEYS[1]) == 0 then redis.call('SET', KEYS[1], ARGV[1], 'NX', 'EX', tonumber(ARGV[2])); return 1; end; return 0;",
            Long.class);

    private record LocalEntry(String value, Instant expiresAt) {
        boolean isExpired(Instant now) {
            return expiresAt != null && !expiresAt.isAfter(now);
        }
    }

    private final StringRedisTemplate redisTemplate;
    private final boolean redisEnabled;
    private final AtomicBoolean forceDegraded = new AtomicBoolean(false);
    private final Map<String, LocalEntry> localFallback = new ConcurrentHashMap<>();

    public RedisGuardService(
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            @Value("${shop.redis.enabled:true}") boolean redisEnabled) {
        this.redisTemplate = redisTemplateProvider.getIfAvailable();
        this.redisEnabled = redisEnabled;
    }

    /** 仅供降级集成测试验证 Redis 不可用时的平滑降级路径。 */
    public void setForceDegradedForTest(boolean degraded) {
        this.forceDegraded.set(degraded);
    }

    public boolean isUsingRealRedis() {
        return redisEnabled && !forceDegraded.get() && redisTemplate != null;
    }

    public boolean pingRedis() {
        if (!isUsingRealRedis()) {
            return false;
        }
        try {
            String pong = redisTemplate.execute((RedisConnection conn) -> conn.ping());
            return pong != null && !pong.isBlank();
        } catch (RuntimeException ex) {
            log.warn("Redis ping failed, running in degraded mode: {}", ex.getMessage());
            return false;
        }
    }

    /**
     * 主动查单 5 秒冷却原子占位：pay:sync:cd:{paymentNo}。
     * 返回 true 表示拿到本次上游查单资格；false 表示处于冷却中。
     */
    public boolean tryAcquirePaySyncCooldown(String paymentNo, Duration ttl) {
        return setIfAbsent("pay:sync:cd:" + paymentNo, "1", ttl);
    }

    public int getPaySyncCooldownRemainingSec(String paymentNo) {
        return (int) Math.max(0L, getTtlSeconds("pay:sync:cd:" + paymentNo));
    }

    /** 简单固定窗口限流：返回 true 表示放行，false 表示超限。 */
    public boolean allowRateLimit(String bucketKey, int maxRequests, Duration window) {
        long count = incrementWithTtl("rl:" + bucketKey, window);
        return count <= maxRequests;
    }

    public boolean tryAcquireCheckoutSendCooldown(String emailHash, Duration cooldown) {
        return setIfAbsent("checkout:cd:" + emailHash, "1", cooldown);
    }

    public int getCheckoutSendCooldownRemainingSec(String emailHash) {
        return (int) Math.max(0L, getTtlSeconds("checkout:cd:" + emailHash));
    }

    public boolean allowCheckoutEmailHourly(String emailHash, int maxPerHour) {
        return allowRateLimit("checkout:email:h:" + emailHash, maxPerHour, Duration.ofHours(1));
    }

    public boolean allowCheckoutIpHourly(String ipHash, int maxPerHour) {
        return allowRateLimit("checkout:ip:h:" + ipHash, maxPerHour, Duration.ofHours(1));
    }

    public void storeCheckoutCode(String emailHash, String code, Duration ttl) {
        setValue("checkout:code:" + emailHash, code, ttl);
    }

    public boolean consumeCheckoutCodeIfMatches(String emailHash, String candidateCode) {
        return consumeCheckoutCodeIfMatches(emailHash, candidateCode, "");
    }

    public record CheckoutCodeConsumeResult(long remainingTtlSeconds) {
        public boolean newlyConsumed() { return remainingTtlSeconds > 0; }
        public boolean sameIdempotencyReplay() { return remainingTtlSeconds == -2; }
        public boolean failed() { return remainingTtlSeconds == 0; }
    }

    public CheckoutCodeConsumeResult consumeCheckoutCode(String emailHash, String candidateCode, String idempotencyKey) {
        if (candidateCode == null || candidateCode.isBlank()) return new CheckoutCodeConsumeResult(0);
        String trimmedCode = candidateCode.trim();
        String trimmedIdem = idempotencyKey == null ? "" : idempotencyKey.trim();
        String fullKey = "checkout:code:" + emailHash;
        String idemBindKey = "checkout:code:idem:" + emailHash + ":" + trimmedCode;
        if (isUsingRealRedis()) {
            try {
                Long res = redisTemplate.execute(CONSUME_CHECKOUT_CODE_SCRIPT,
                        List.of(fullKey, idemBindKey), trimmedCode, trimmedIdem);
                return new CheckoutCodeConsumeResult(res == null ? 0 : res);
            } catch (RuntimeException ex) {
                log.warn("Redis checkout atomic consume failed for key={}, fallback to local memory: {}", fullKey, ex.getMessage());
            }
        }
        return new CheckoutCodeConsumeResult(localConsumeCheckoutIfMatchesWithTtl(fullKey, idemBindKey, trimmedCode, trimmedIdem));
    }

    public boolean consumeCheckoutCodeIfMatches(
            String emailHash, String candidateCode, String idempotencyKey) {
        CheckoutCodeConsumeResult result = consumeCheckoutCode(emailHash, candidateCode, idempotencyKey);
        return result.newlyConsumed() || result.sameIdempotencyReplay();
    }

    public boolean restoreCheckoutCodeIfAbsent(String emailHash, String code, long ttlSeconds, String idempotencyKey) {
        if (ttlSeconds <= 0 || code == null || code.isBlank()) return false;
        String codeKey = "checkout:code:" + emailHash;
        String bindKey = "checkout:code:idem:" + emailHash + ":" + code.trim();
        if (isUsingRealRedis()) {
            try {
                Long result = redisTemplate.execute(RESTORE_CHECKOUT_CODE_SCRIPT,
                        List.of(codeKey, bindKey), code.trim(), String.valueOf(ttlSeconds), idempotencyKey == null ? "" : idempotencyKey.trim());
                return Long.valueOf(1L).equals(result);
            } catch (RuntimeException ex) {
                log.warn("Redis checkout code restore failed for key={}, fallback to local memory: {}", codeKey, ex.getMessage());
            }
        }
        synchronized (localFallback) {
            Instant now = Instant.now();
            if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                LocalEntry owner = localFallback.get(bindKey);
                if (owner != null && idempotencyKey.trim().equals(owner.value())) {
                    localFallback.remove(bindKey);
                }
            }
            LocalEntry current = localFallback.get(codeKey);
            if (current != null && !current.isExpired(now)) return false;
            localFallback.put(codeKey, new LocalEntry(code.trim(), now.plusSeconds(ttlSeconds)));
            return true;
        }
    }

    public boolean isCheckoutLocked(String emailHash) {
        return getValue("checkout:lock:" + emailHash) != null;
    }

    public long recordCheckoutFailure(String emailHash, int maxFailures, Duration lockDuration) {
        long failures = incrementWithTtl("checkout:fail:" + emailHash, lockDuration);
        if (failures >= maxFailures) {
            setValue("checkout:lock:" + emailHash, "1", lockDuration);
        }
        return failures;
    }

    public void clearCheckoutState(String emailHash) {
        deleteKey("checkout:code:" + emailHash);
        clearCheckoutFailureState(emailHash);
    }

    public void clearCheckoutFailureState(String emailHash) {
        deleteKey("checkout:fail:" + emailHash);
        deleteKey("checkout:lock:" + emailHash);
    }

    public void clearCheckoutSendCooldown(String emailHash) {
        deleteKey("checkout:cd:" + emailHash);
    }

    public String getCheckoutCode(String emailHash) {
        return getValue("checkout:code:" + emailHash);
    }

    public void clearCheckoutAllForTest(String emailHash, String ipHash) {
        clearCheckoutState(emailHash);
        clearCheckoutSendCooldown(emailHash);
        deleteKey("rl:checkout:email:h:" + emailHash);
        if (ipHash != null && !ipHash.isBlank()) {
            clearCheckoutIpLimitForTest(ipHash);
        }
    }

    public void clearCheckoutIpLimitForTest(String ipHash) {
        deleteKey("rl:checkout:ip:h:" + ipHash);
    }

    public boolean tryAcquireRecoverySendCooldown(String emailHash, Duration cooldown) {
        return setIfAbsent("recovery:cd:" + emailHash, "1", cooldown);
    }

    public boolean allowRecoveryEmailHourly(String emailHash, int maxPerHour) {
        return allowRateLimit("recovery:email:h:" + emailHash, maxPerHour, Duration.ofHours(1));
    }

    public boolean allowRecoveryIpHourly(String ipHash, int maxPerHour) {
        return allowRateLimit("recovery:ip:h:" + ipHash, maxPerHour, Duration.ofHours(1));
    }

    public void storeRecoveryCode(String key, String code, Duration ttl) {
        setValue("recovery:code:" + key, code, ttl);
    }

    public String getRecoveryCode(String key) {
        return getValue("recovery:code:" + key);
    }

    /**
     * 原子比对并一次性消费找回验证码（防并发双成功）。
     * 返回 true 表示校验通过并已原子删除；false 表示不存在、已过期或不匹配。
     */
    public boolean consumeRecoveryCodeIfMatches(String key, String candidateCode) {
        if (candidateCode == null || candidateCode.isBlank()) {
            return false;
        }
        String fullKey = "recovery:code:" + key;
        String trimmed = candidateCode.trim();
        if (isUsingRealRedis()) {
            try {
                Long res = redisTemplate.execute(CONSUME_CODE_SCRIPT, List.of(fullKey), trimmed);
                return Long.valueOf(1L).equals(res);
            } catch (RuntimeException ex) {
                log.warn("Redis atomic consume failed for key={}, fallback to local memory: {}", fullKey, ex.getMessage());
            }
        }
        return localConsumeIfMatches(fullKey, trimmed);
    }

    public void deleteRecoveryCode(String key) {
        deleteKey("recovery:code:" + key);
    }

    public boolean isRecoveryLocked(String emailHash) {
        return getValue("recovery:lock:" + emailHash) != null;
    }

    public long recordRecoveryFailure(String emailHash, int maxFailures, Duration lockDuration) {
        long failures = incrementWithTtl("recovery:fail:" + emailHash, lockDuration);
        if (failures >= maxFailures) {
            setValue("recovery:lock:" + emailHash, "1", lockDuration);
        }
        return failures;
    }

    public void clearRecoveryState(String emailHash, String codeKey) {
        deleteRecoveryCode(codeKey);
        deleteKey("recovery:fail:" + emailHash);
        deleteKey("recovery:lock:" + emailHash);
    }

    public void clearRecoveryAllForTest(String emailHash, String codeKey) {
        clearRecoveryState(emailHash, codeKey);
        deleteKey("recovery:cd:" + emailHash);
        deleteKey("rl:recovery:email:h:" + emailHash);
    }

    public void clearRecoveryIpLimitForTest(String ipHash) {
        deleteKey("rl:recovery:ip:h:" + ipHash);
    }

    public void clearPaySyncCooldownForTest(String paymentNo) {
        deleteKey("pay:sync:cd:" + paymentNo);
    }

    public boolean setIfAbsent(String key, String value, Duration ttl) {
        if (isUsingRealRedis()) {
            try {
                Boolean ok = redisTemplate.opsForValue().setIfAbsent(key, value, ttl);
                return Boolean.TRUE.equals(ok);
            } catch (RuntimeException ex) {
                log.warn("Redis setIfAbsent failed for key={}, fallback to local memory: {}", key, ex.getMessage());
            }
        }
        return localSetIfAbsent(key, value, ttl);
    }

    public void setValue(String key, String value, Duration ttl) {
        if (isUsingRealRedis()) {
            try {
                redisTemplate.opsForValue().set(key, value, ttl);
                return;
            } catch (RuntimeException ex) {
                log.warn("Redis set failed for key={}, fallback to local memory: {}", key, ex.getMessage());
            }
        }
        localFallback.put(key, new LocalEntry(value, Instant.now().plus(ttl)));
    }

    public String getValue(String key) {
        if (isUsingRealRedis()) {
            try {
                return redisTemplate.opsForValue().get(key);
            } catch (RuntimeException ex) {
                log.warn("Redis get failed for key={}, fallback to local memory: {}", key, ex.getMessage());
            }
        }
        return localGet(key);
    }

    public void deleteKey(String key) {
        localFallback.remove(key);
        if (isUsingRealRedis()) {
            try {
                redisTemplate.delete(key);
            } catch (RuntimeException ex) {
                log.warn("Redis delete failed for key={}: {}", key, ex.getMessage());
            }
        }
    }

    public long incrementWithTtl(String key, Duration ttl) {
        if (isUsingRealRedis()) {
            try {
                Long val = redisTemplate.opsForValue().increment(key);
                if (val != null && val == 1L) {
                    redisTemplate.expire(key, ttl);
                }
                return val == null ? 1L : val;
            } catch (RuntimeException ex) {
                log.warn("Redis increment failed for key={}, fallback to local memory: {}", key, ex.getMessage());
            }
        }
        return localIncrement(key, ttl);
    }

    public long getTtlSeconds(String key) {
        if (isUsingRealRedis()) {
            try {
                Long ttl = redisTemplate.getExpire(key, TimeUnit.SECONDS);
                return ttl == null || ttl < 0 ? 0L : ttl;
            } catch (RuntimeException ex) {
                log.warn("Redis ttl failed for key={}, fallback to local memory: {}", key, ex.getMessage());
            }
        }
        Instant now = Instant.now();
        LocalEntry entry = localFallback.get(key);
        if (entry == null || entry.isExpired(now)) {
            localFallback.remove(key);
            return 0L;
        }
        long millis = Duration.between(now, entry.expiresAt()).toMillis();
        return millis <= 0 ? 0L : (long) Math.ceil(millis / 1000.0);
    }

    private long localConsumeCheckoutIfMatchesWithTtl(String codeKey, String idemBindKey, String candidate, String idempotencyKey) {
        Instant now = Instant.now();
        synchronized (localFallback) {
            LocalEntry existing = localFallback.get(codeKey);
            if (existing != null && !existing.isExpired(now) && candidate.equals(existing.value())) {
                long ttl = Math.max(1L, (long) Math.ceil(Duration.between(now, existing.expiresAt()).toMillis() / 1000.0));
                localFallback.remove(codeKey);
                if (!idempotencyKey.isEmpty()) localFallback.put(idemBindKey, new LocalEntry(idempotencyKey, now.plusSeconds(30)));
                return ttl;
            }
            if (existing != null && existing.isExpired(now)) localFallback.remove(codeKey);
            if (!idempotencyKey.isEmpty()) {
                LocalEntry owner = localFallback.get(idemBindKey);
                if (owner != null && !owner.isExpired(now) && idempotencyKey.equals(owner.value())) return -2;
                if (owner != null && owner.isExpired(now)) localFallback.remove(idemBindKey);
            }
            return 0;
        }
    }

    private boolean localConsumeIfMatches(String key, String candidate) {
        Instant now = Instant.now();
        AtomicInteger outcome = new AtomicInteger(0);
        localFallback.compute(key, (k, existing) -> {
            if (existing == null || existing.isExpired(now)) {
                outcome.set(-1);
                return null;
            }
            if (candidate.equals(existing.value())) {
                outcome.set(1);
                return null;
            }
            outcome.set(0);
            return existing;
        });
        return outcome.get() == 1;
    }

    private boolean localSetIfAbsent(String key, String value, Duration ttl) {
        Instant now = Instant.now();
        AtomicBoolean acquired = new AtomicBoolean(false);
        localFallback.compute(key, (k, existing) -> {
            if (existing == null || existing.isExpired(now)) {
                acquired.set(true);
                return new LocalEntry(value, now.plus(ttl));
            }
            return existing;
        });
        return acquired.get();
    }

    private String localGet(String key) {
        Instant now = Instant.now();
        LocalEntry entry = localFallback.get(key);
        if (entry == null || entry.isExpired(now)) {
            localFallback.remove(key);
            return null;
        }
        return entry.value();
    }

    private long localIncrement(String key, Duration ttl) {
        Instant now = Instant.now();
        LocalEntry updated = localFallback.compute(key, (k, existing) -> {
            if (existing == null || existing.isExpired(now)) {
                return new LocalEntry("1", now.plus(ttl));
            }
            long next = Long.parseLong(existing.value()) + 1L;
            return new LocalEntry(Long.toString(next), existing.expiresAt());
        });
        return Long.parseLong(updated.value());
    }
}
