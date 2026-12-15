package cn.tolim.pudans.core.ai.gateway;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import org.springframework.util.StringUtils;

// 解析供应商 Retry-After 响应头并从异常链中提取退避时长。
public final class ProviderRetryAfter {

    private static final Duration MAX_DELAY = Duration.ofHours(24);

    private static final int MAX_CAUSE_DEPTH = 10;

    private ProviderRetryAfter() {}

    // 支持秒数与 HTTP 日期两种格式，非法值按未声明处理。
    public static Duration parse(String header, Instant now) {
        if (!StringUtils.hasText(header) || now == null) {
            return null;
        }
        var value = header.trim();
        if (value.chars().allMatch(Character::isDigit)) {
            try {
                return clamp(Duration.ofSeconds(Long.parseLong(value)));
            } catch (NumberFormatException error) {
                return null;
            }
        }
        try {
            var time = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant();
            return clamp(Duration.between(now, time));
        } catch (DateTimeParseException error) {
            return null;
        }
    }

    // 沿异常链读取 HTTP 层解析出的退避时长，未携带时返回 null。
    public static Duration resolve(Throwable error) {
        var current = error;
        for (var depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (current instanceof ProviderHttpException http && http.retryAfter() != null) {
                return http.retryAfter();
            }
            current = current.getCause();
        }
        return null;
    }

    private static Duration clamp(Duration value) {
        if (value == null || value.isZero() || value.isNegative()) {
            return null;
        }
        return value.compareTo(MAX_DELAY) > 0 ? MAX_DELAY : value;
    }
}
