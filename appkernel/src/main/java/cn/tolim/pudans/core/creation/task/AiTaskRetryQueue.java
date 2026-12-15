package cn.tolim.pudans.core.creation.task;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Component
public class AiTaskRetryQueue {

    private static final Duration RETENTION = Duration.ofDays(7);

    private static final RedisScript<List> DUE_SCRIPT = RedisScript.of("""
            local items = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', ARGV[1],
                                     'LIMIT', 0, ARGV[2])
            if #items > 0 then
              redis.call('ZREM', KEYS[1], unpack(items))
            end
            return items
            """, List.class);

    private final ReactiveStringRedisTemplate redisTemplate;

    public AiTaskRetryQueue(ReactiveStringRedisTemplate redisTemplate) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate");
    }

    public Mono<Void> schedule(UUID taskId, Instant dueAt) {
        if (taskId == null || dueAt == null) {
            throw new IllegalArgumentException("taskId and dueAt must not be null");
        }
        return redisTemplate
                .opsForZSet()
                .add(
                        GenerationTaskKeys.TASK_RETRY_QUEUE,
                        taskId.toString(),
                        dueAt.toEpochMilli())
                .then(redisTemplate.expire(GenerationTaskKeys.TASK_RETRY_QUEUE, RETENTION))
                .then();
    }

    public Mono<Boolean> scheduled(UUID taskId) {
        return redisTemplate
                .opsForZSet()
                .score(GenerationTaskKeys.TASK_RETRY_QUEUE, taskId.toString())
                .map(Objects::nonNull)
                .defaultIfEmpty(false);
    }

    public Flux<UUID> due(Instant now, int limit) {
        return redisTemplate
                .execute(
                        DUE_SCRIPT,
                        List.of(GenerationTaskKeys.TASK_RETRY_QUEUE),
                        List.of(String.valueOf(now.toEpochMilli()), String.valueOf(limit)))
                .next()
                .flatMapIterable(values -> values == null ? List.of() : values)
                .map(value -> UUID.fromString(value.toString()));
    }

    public Mono<Long> depth() {
        return redisTemplate.opsForZSet().size(GenerationTaskKeys.TASK_RETRY_QUEUE).defaultIfEmpty(0L);
    }
}
