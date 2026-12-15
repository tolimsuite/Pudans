package cn.tolim.pudans.infra.redis;

import cn.tolim.pudans.core.creation.task.GenerationTaskKeys;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Component
public class ReactiveRedisChannelLimits {

    private static final Duration DEFAULT_SLOT_TTL = Duration.ofMinutes(10);

    private static final Duration DEFAULT_RATE_WINDOW = Duration.ofMinutes(1);

    private static final Duration DEFAULT_RENEW_INTERVAL = Duration.ofSeconds(30);

    private static final RedisScript<Long> ACQUIRE_SCRIPT = RedisScript.of("""
            local now = tonumber(ARGV[1])
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now)
            local existing = redis.call('ZSCORE', KEYS[1], ARGV[6])
            if existing then
              local rate = tonumber(ARGV[3])
              if rate > 0 then
                local count = tonumber(redis.call('GET', KEYS[2]) or '0')
                if count >= rate then
                  return 0
                end
                if redis.call('INCR', KEYS[2]) == 1 then
                  redis.call('PEXPIRE', KEYS[2], ARGV[4])
                end
              end
              redis.call('ZADD', KEYS[1], now + tonumber(ARGV[5]), ARGV[6])
              redis.call('PEXPIRE', KEYS[1], ARGV[5])
              return 1
            end
            if redis.call('ZCARD', KEYS[1]) >= tonumber(ARGV[2]) then
              return 0
            end
            local rate = tonumber(ARGV[3])
            if rate > 0 then
              local count = tonumber(redis.call('GET', KEYS[2]) or '0')
              if count >= rate then
                return 0
              end
              if redis.call('INCR', KEYS[2]) == 1 then
                redis.call('PEXPIRE', KEYS[2], ARGV[4])
              end
            end
            redis.call('ZADD', KEYS[1], now + tonumber(ARGV[5]), ARGV[6])
            redis.call('PEXPIRE', KEYS[1], ARGV[5])
            return 1
            """, Long.class);

    private static final RedisScript<Long> RENEW_SCRIPT = RedisScript.of("""
            local now = tonumber(ARGV[1])
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now)
            if redis.call('ZSCORE', KEYS[1], ARGV[2]) then
              redis.call('ZADD', KEYS[1], now + tonumber(ARGV[3]), ARGV[2])
              redis.call('PEXPIRE', KEYS[1], ARGV[3])
              return 1
            end
            return 0
            """, Long.class);

    private static final RedisScript<Long> RELEASE_SCRIPT = RedisScript.of("""
            return redis.call('ZREM', KEYS[1], ARGV[1])
            """, Long.class);

    private final ReactiveStringRedisTemplate redisTemplate;

    private final Clock clock;

    private final Duration slotTtl;

    private final Duration rateWindow;

    private final Duration renewInterval;

    @Autowired
    public ReactiveRedisChannelLimits(ReactiveStringRedisTemplate redisTemplate) {
        this(
                redisTemplate,
                Clock.systemUTC(),
                DEFAULT_SLOT_TTL,
                DEFAULT_RATE_WINDOW,
                DEFAULT_RENEW_INTERVAL);
    }

    ReactiveRedisChannelLimits(
            ReactiveStringRedisTemplate redisTemplate,
            Clock clock,
            Duration slotTtl,
            Duration rateWindow,
            Duration renewInterval) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.slotTtl = positive(slotTtl, "slotTtl");
        this.rateWindow = positive(rateWindow, "rateWindow");
        this.renewInterval = positive(renewInterval, "renewInterval");
    }

    public record Slot(String key, String token, Duration ttl) {

        public Slot {
            if (key == null || key.isBlank() || token == null || token.isBlank()) {
                throw new IllegalArgumentException("slot key and token must not be blank");
            }
            positive(ttl, "ttl");
        }
    }

    // 渠道 rate_limit 按每分钟供应商请求数解释（含状态轮询），0 表示不限制。
    public Mono<Optional<Slot>> acquire(
            UUID channelId, String member, int maxConcurrency, Integer rateLimit) {
        if (channelId == null) {
            throw new IllegalArgumentException("channelId must not be null");
        }
        if (member == null || member.isBlank()) {
            throw new IllegalArgumentException("member must not be blank");
        }
        var limit = Math.max(1, maxConcurrency);
        var rate = rateLimit == null ? 0 : Math.max(0, rateLimit);
        var slotKey = GenerationTaskKeys.channelSlots(channelId);
        return redisTemplate
                .execute(
                        ACQUIRE_SCRIPT,
                        List.of(slotKey, GenerationTaskKeys.channelRate(channelId)),
                        List.of(
                                String.valueOf(clock.millis()),
                                String.valueOf(limit),
                                String.valueOf(rate),
                                String.valueOf(rateWindow.toMillis()),
                                String.valueOf(slotTtl.toMillis()),
                                member))
                .next()
                .map(result -> result != null && result > 0
                        ? Optional.of(new Slot(slotKey, member, slotTtl))
                        : Optional.<Slot>empty())
                .defaultIfEmpty(Optional.empty());
    }

    public Mono<Boolean> renew(Slot slot) {
        Objects.requireNonNull(slot, "slot");
        return apply(
                        RENEW_SCRIPT,
                        List.of(slot.key()),
                        List.of(
                                String.valueOf(clock.millis()),
                                slot.token(),
                                String.valueOf(slot.ttl().toMillis())))
                .next()
                .map(result -> result != null && result > 0)
                .defaultIfEmpty(false);
    }

    public Mono<Boolean> release(Slot slot) {
        Objects.requireNonNull(slot, "slot");
        return apply(RELEASE_SCRIPT, List.of(slot.key()), List.of(slot.token()))
                .next()
                .map(result -> result != null && result > 0)
                .defaultIfEmpty(false);
    }

    public Flux<Boolean> heartbeats(Slot slot) {
        return Flux.interval(renewInterval)
                .concatMap(ignored -> renew(slot))
                .takeWhile(Boolean::booleanValue);
    }

    private Flux<Long> apply(RedisScript<Long> script, List<String> keys, List<String> arguments) {
        return redisTemplate.execute(script, keys, arguments);
    }

    private static Duration positive(Duration value, String name) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }
}
