package cn.tolim.pudans.infra.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.core.creation.task.GenerationTaskKeys;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class ReactiveRedisChannelLimitsTest {

    private static final UUID CHANNEL_ID = UUID.randomUUID();

    private static final Instant NOW = Instant.parse("2026-12-15T08:00:00Z");

    @Mock
    private ReactiveStringRedisTemplate redisTemplate;

    private ReactiveRedisChannelLimits limits;

    @BeforeEach
    void setUp() {
        limits = new ReactiveRedisChannelLimits(
                redisTemplate,
                Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(5),
                Duration.ofMinutes(1),
                Duration.ofSeconds(30));
    }

    @Test
    void acquiresAChannelSlotAndConsumesTheRateWindow() {
        var slotKey = GenerationTaskKeys.channelSlots(CHANNEL_ID);
        var rateKey = GenerationTaskKeys.channelRate(CHANNEL_ID);
        when(redisTemplate.execute(
                        ArgumentMatchers.<RedisScript<Long>>argThat(script -> script
                                .getScriptAsString()
                                .contains("ZCARD")
                                && script.getScriptAsString().contains("ZADD")),
                        eq(List.of(slotKey, rateKey)),
                        anyList()))
                .thenReturn(Flux.just(1L));

        StepVerifier.create(limits.acquire(CHANNEL_ID, CHANNEL_ID + "-task", 30, 300))
                .assertNext(slot -> {
                    assertThat(slot).isPresent();
                    assertThat(slot.get().key()).isEqualTo(slotKey);
                    assertThat(slot.get().ttl()).isEqualTo(Duration.ofMinutes(5));
                })
                .verifyComplete();

        var arguments = ArgumentCaptor.forClass(List.class);
        verify(redisTemplate).execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(slotKey, rateKey)),
                arguments.capture());
        assertThat(arguments.getValue())
                .hasSize(6)
                .contains("30", "300", "60000", "300000");
    }

    @Test
    void returnsEmptyWhenTheChannelIsFull() {
        when(redisTemplate.execute(
                        ArgumentMatchers.<RedisScript<Long>>any(), anyList(), anyList()))
                .thenReturn(Flux.just(0L));

        StepVerifier.create(limits.acquire(CHANNEL_ID, CHANNEL_ID + "-task", 1, null))
                .assertNext(slot -> assertThat(slot).isEmpty())
                .verifyComplete();
    }

    @Test
    void renewsAndReleasesTheChannelSlotWithItsToken() {
        var slot = new ReactiveRedisChannelLimits.Slot(
                GenerationTaskKeys.channelSlots(CHANNEL_ID),
                "channel-token",
                Duration.ofMinutes(5));
        when(redisTemplate.execute(
                        ArgumentMatchers.<RedisScript<Long>>any(), anyList(), anyList()))
                .thenReturn(Flux.just(1L));

        StepVerifier.create(limits.renew(slot)).expectNext(true).verifyComplete();
        StepVerifier.create(limits.release(slot)).expectNext(true).verifyComplete();
    }
}
