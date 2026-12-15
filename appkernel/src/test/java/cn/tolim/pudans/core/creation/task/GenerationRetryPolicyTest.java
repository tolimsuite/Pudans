package cn.tolim.pudans.core.creation.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class GenerationRetryPolicyTest {

    @Test
    void growsExponentiallyAndCapsAtFiveMinutes() {
        assertThat(GenerationRetryPolicy.delay(1))
                .isBetween(Duration.ofSeconds(8), Duration.ofSeconds(12));
        assertThat(GenerationRetryPolicy.delay(2))
                .isBetween(Duration.ofSeconds(16), Duration.ofSeconds(24));
        assertThat(GenerationRetryPolicy.delay(10))
                .isBetween(Duration.ofMinutes(4), Duration.ofMinutes(6));
    }

    @Test
    void honorsProviderRetryAfterAndCapsItAtThirtyMinutes() {
        assertThat(GenerationRetryPolicy.delay(1, Duration.ofSeconds(120)))
                .isEqualTo(Duration.ofSeconds(120));
        assertThat(GenerationRetryPolicy.delay(3, Duration.ofSeconds(20)))
                .isBetween(Duration.ofSeconds(32), Duration.ofSeconds(48));
        assertThat(GenerationRetryPolicy.delay(1, Duration.ofHours(2)))
                .isEqualTo(GenerationRetryPolicy.MAX_PROVIDER_DELAY);
        assertThat(GenerationRetryPolicy.delay(1, null))
                .isBetween(Duration.ofSeconds(8), Duration.ofSeconds(12));
    }
}
