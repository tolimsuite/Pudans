package cn.tolim.pudans.core.creation.task;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

final class GenerationRetryPolicy {

    static final Duration BASE_DELAY = Duration.ofSeconds(10);

    static final Duration MAX_DELAY = Duration.ofMinutes(5);

    static final Duration MAX_PROVIDER_DELAY = Duration.ofMinutes(30);

    private static final double JITTER = 0.2;

    private GenerationRetryPolicy() {}

    // 供应商明确给出 Retry-After 时取策略退避与该值的较大者，避免提前重试再次触发限流。
    static Duration delay(int attemptNo, Duration retryAfter) {
        var policy = delay(attemptNo);
        if (retryAfter == null || retryAfter.isZero() || retryAfter.isNegative()) {
            return policy;
        }
        var requested = retryAfter.compareTo(MAX_PROVIDER_DELAY) > 0
                ? MAX_PROVIDER_DELAY
                : retryAfter;
        return requested.compareTo(policy) > 0 ? requested : policy;
    }

    static Duration delay(int attemptNo) {
        var exponent = Math.min(Math.max(attemptNo - 1, 0), 5);
        var base = Math.min(BASE_DELAY.toMillis() << exponent, MAX_DELAY.toMillis());
        var jitter = (long) (base * JITTER);
        var offset = jitter == 0
                ? 0
                : ThreadLocalRandom.current().nextLong(-jitter, jitter + 1);
        return Duration.ofMillis(Math.max(1_000, base + offset));
    }
}
