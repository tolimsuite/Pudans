package cn.tolim.pudans.core.creation.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskStartRequest;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class GenerationSensitivePromptGuardTest {

    private static final RequestIdentity ALICE = new RequestIdentity("alice", "workspace-a");

    private static final UUID MODEL_ID = UUID.randomUUID();

    private static final Duration TTL = Duration.ofMinutes(15);

    @Mock
    ReactiveStringRedisTemplate redisTemplate;

    @Mock
    ReactiveValueOperations<String, String> values;

    private GenerationSensitivePromptGuard guard;

    @BeforeEach
    void setUp() {
        guard = new GenerationSensitivePromptGuard(redisTemplate, TTL);
    }

    @Test
    void keyCoversOwnerPromptAssetsModelProviderAndOperation() {
        var base = GenerationSensitivePromptGuard.key(
                "alice", "提示词", List.of("asset-2", "asset-1"), MODEL_ID, "DashScope", "text");

        assertThat(base).startsWith(GenerationSensitivePromptGuard.KEY_PREFIX);
        assertThat(GenerationSensitivePromptGuard.key(
                        "alice", "提示词", List.of("asset-1", "asset-2"), MODEL_ID, "dashscope", "text"))
                .isEqualTo(base);
        assertThat(GenerationSensitivePromptGuard.key(
                        "bob", "提示词", List.of("asset-1", "asset-2"), MODEL_ID, "dashscope", "text"))
                .isNotEqualTo(base);
        assertThat(GenerationSensitivePromptGuard.key(
                        "alice", "新的提示词", List.of("asset-1", "asset-2"), MODEL_ID, "dashscope", "text"))
                .isNotEqualTo(base);
        assertThat(GenerationSensitivePromptGuard.key(
                        "alice", "提示词", List.of("asset-1"), MODEL_ID, "dashscope", "text"))
                .isNotEqualTo(base);
        assertThat(GenerationSensitivePromptGuard.key(
                        "alice", "提示词", List.of("asset-1", "asset-2"), UUID.randomUUID(), "dashscope", "text"))
                .isNotEqualTo(base);
        assertThat(GenerationSensitivePromptGuard.key(
                        "alice", "提示词", List.of("asset-1", "asset-2"), MODEL_ID, "minimax", "text"))
                .isNotEqualTo(base);
        assertThat(GenerationSensitivePromptGuard.key(
                        "alice", "提示词", List.of("asset-1", "asset-2"), MODEL_ID, "dashscope", "reference"))
                .isNotEqualTo(base);
    }

    @Test
    void blocksOnlyWhenTheExactCombinationWasMarked() {
        when(redisTemplate.hasKey(anyString())).thenReturn(Mono.just(true));

        StepVerifier.create(guard.blocked(ALICE, request(), "dashscope"))
                .expectNext(true)
                .verifyComplete();

        var key = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate).hasKey(key.capture());
        assertThat(key.getValue()).isEqualTo(GenerationSensitivePromptGuard.key(
                "alice", "prompt", List.of("asset-1"), MODEL_ID, "dashscope", "text"));
    }

    @Test
    void marksTheCombinationForTheConfiguredTtl() {
        var task = task();
        when(redisTemplate.opsForValue()).thenReturn(values);
        when(values.set(anyString(), eq("1"), eq(TTL))).thenReturn(Mono.just(true));

        StepVerifier.create(guard.mark(task, "dashscope")).verifyComplete();

        var key = ArgumentCaptor.forClass(String.class);
        verify(values).set(key.capture(), eq("1"), eq(TTL));
        assertThat(key.getValue()).isEqualTo(GenerationSensitivePromptGuard.key(
                "alice", "prompt", List.of("asset-1"), MODEL_ID, "dashscope", "text"));
    }

    @Test
    void failsOpenWhenRedisIsUnavailable() {
        when(redisTemplate.hasKey(anyString()))
                .thenReturn(Mono.error(new IllegalStateException("redis down")));
        when(redisTemplate.opsForValue()).thenReturn(values);
        when(values.set(anyString(), eq("1"), eq(TTL)))
                .thenReturn(Mono.error(new IllegalStateException("redis down")));

        StepVerifier.create(guard.blocked(ALICE, request(), "dashscope"))
                .expectNext(false)
                .verifyComplete();
        StepVerifier.create(guard.mark(task(), "dashscope")).verifyComplete();
    }

    private static GenerationTaskStartRequest request() {
        return new GenerationTaskStartRequest(
                "image",
                "text",
                MODEL_ID,
                "prompt",
                Map.of("ratio", "1:1"),
                List.of("asset-1"),
                null,
                null,
                null,
                null,
                null);
    }

    private static GenerationTask task() {
        return new GenerationTask(
                UUID.randomUUID(),
                "alice",
                "workspace-a",
                null,
                null,
                null,
                null,
                GenerationTask.MediaType.IMAGE,
                GenerationTask.Operation.TEXT,
                MODEL_ID,
                "prompt",
                Map.of("ratio", "1:1"),
                List.of("asset-1"),
                GenerationTask.Status.FAILED,
                true,
                "provider-task-1",
                List.of(),
                "generation-input-sensitive",
                "敏感",
                UUID.randomUUID(),
                "request-1",
                Instant.parse("2026-11-25T08:00:00Z"),
                Instant.parse("2026-11-25T08:00:01Z"),
                Instant.parse("2026-11-25T08:00:02Z"));
    }
}
