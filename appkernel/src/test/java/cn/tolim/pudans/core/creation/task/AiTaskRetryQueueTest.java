package cn.tolim.pudans.core.creation.task;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveZSetOperations;
import org.springframework.data.redis.core.script.RedisScript;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class AiTaskRetryQueueTest {

    private static final UUID TASK_ID = UUID.randomUUID();

    private static final Instant DUE_AT = Instant.parse("2026-12-15T08:00:10Z");

    @Mock
    ReactiveStringRedisTemplate redisTemplate;

    @Mock
    ReactiveZSetOperations<String, String> zSetOperations;

    private AiTaskRetryQueue retryQueue;

    @BeforeEach
    void setUp() {
        retryQueue = new AiTaskRetryQueue(redisTemplate);
    }

    @Test
    void schedulesTaskAtItsDueTime() {
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        when(zSetOperations.add(
                        GenerationTaskKeys.TASK_RETRY_QUEUE,
                        TASK_ID.toString(),
                        DUE_AT.toEpochMilli()))
                .thenReturn(Mono.just(true));
        when(redisTemplate.expire(
                        GenerationTaskKeys.TASK_RETRY_QUEUE, Duration.ofDays(7)))
                .thenReturn(Mono.just(true));

        StepVerifier.create(retryQueue.schedule(TASK_ID, DUE_AT)).verifyComplete();

        verify(zSetOperations).add(
                GenerationTaskKeys.TASK_RETRY_QUEUE,
                TASK_ID.toString(),
                DUE_AT.toEpochMilli());
    }

    @Test
    void reportsWhetherATaskIsStillDelayed() {
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        when(zSetOperations.score(GenerationTaskKeys.TASK_RETRY_QUEUE, TASK_ID.toString()))
                .thenReturn(Mono.just(1.0));

        StepVerifier.create(retryQueue.scheduled(TASK_ID))
                .expectNext(true)
                .verifyComplete();
    }

    @Test
    void atomicallyPopsDueTasks() {
        when(redisTemplate.execute(
                        ArgumentMatchers.<RedisScript<List>>any(), anyList(), anyList()))
                .thenReturn(Flux.just(List.of(TASK_ID.toString())));

        StepVerifier.create(retryQueue.due(DUE_AT, 100))
                .expectNext(TASK_ID)
                .verifyComplete();

        verify(redisTemplate).execute(
                ArgumentMatchers.<RedisScript<List>>any(),
                eq(List.of(GenerationTaskKeys.TASK_RETRY_QUEUE)),
                eq(List.of(String.valueOf(DUE_AT.toEpochMilli()), "100")));
    }

    @Test
    void countsDelayedTasks() {
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        when(zSetOperations.size(GenerationTaskKeys.TASK_RETRY_QUEUE)).thenReturn(Mono.just(3L));

        StepVerifier.create(retryQueue.depth())
                .expectNext(3L)
                .verifyComplete();
    }
}
