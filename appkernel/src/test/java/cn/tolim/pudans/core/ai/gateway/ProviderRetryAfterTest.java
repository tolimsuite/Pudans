package cn.tolim.pudans.core.ai.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ProviderRetryAfterTest {

    private static final Instant NOW = Instant.parse("2026-12-15T08:00:00Z");

    @Test
    void parsesDelaySecondsAndHttpDates() {
        assertThat(ProviderRetryAfter.parse("120", NOW)).isEqualTo(Duration.ofSeconds(120));
        var date = DateTimeFormatter.RFC_1123_DATE_TIME
                .withZone(ZoneOffset.UTC)
                .format(NOW.plusSeconds(90));
        assertThat(ProviderRetryAfter.parse(date, NOW)).isEqualTo(Duration.ofSeconds(90));
    }

    @Test
    void ignoresInvalidOrExpiredHeaders() {
        assertThat(ProviderRetryAfter.parse("not-a-date", NOW)).isNull();
        assertThat(ProviderRetryAfter.parse("-5", NOW)).isNull();
        assertThat(ProviderRetryAfter.parse("0", NOW)).isNull();
        assertThat(ProviderRetryAfter.parse(" ", NOW)).isNull();
        var expired = DateTimeFormatter.RFC_1123_DATE_TIME
                .withZone(ZoneOffset.UTC)
                .format(NOW.minusSeconds(30));
        assertThat(ProviderRetryAfter.parse(expired, NOW)).isNull();
    }

    @Test
    void resolvesRetryAfterThroughTheCauseChain() {
        var error = new IllegalStateException(
                "wrapped",
                new ProviderHttpException(
                        HttpStatus.BAD_GATEWAY,
                        "ai-provider-request-http-error",
                        "供应商接口返回 HTTP 429。",
                        Duration.ofSeconds(45),
                        null));

        assertThat(ProviderRetryAfter.resolve(error)).isEqualTo(Duration.ofSeconds(45));
        assertThat(ProviderRetryAfter.resolve(new IllegalStateException("none"))).isNull();
    }
}
