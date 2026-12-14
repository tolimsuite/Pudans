package cn.tolim.pudans.core.ai.gateway;

import cn.tolim.pudans.infra.exception.ApiException;
import dev.langchain4j.exception.HttpException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.util.StringUtils;

// 集中识别供应商错误信号，Agent 与媒体生成共用同一套敏感内容判断。
public final class ProviderFailureSignals {

    private static final int MAX_CAUSE_DEPTH = 10;

    private static final Pattern STATUS_PATTERN =
            Pattern.compile("(?i)(?:http|status|code)[^0-9]{0,8}([45][0-9]{2})");

    private static final Pattern LOOSE_STATUS_PATTERN = Pattern.compile("\\b([45][0-9]{2})\\b");

    private ProviderFailureSignals() {}

    public static boolean sensitiveInput(String code, String message) {
        var detail = detail(code, message);
        return detail.contains("1026")
                || detail.contains("new_sensitive")
                || detail.contains("input_sensitive")
                || detail.contains("input text sensitive")
                || detail.contains("generation-input-sensitive")
                || detail.contains("agent-input-sensitive")
                || detail.contains("content_filtered")
                || detail.contains("content_filter")
                || detail.contains("input_sensitive_type");
    }

    public static boolean invalidRequest(String code, String message) {
        var detail = detail(code, message);
        return detail.contains("invalid_request")
                || detail.contains("invalid request")
                || detail.contains("request_invalid")
                || detail.contains("bad request")
                || detail.contains("参数错误")
                || detail.contains("参数无效")
                || detail.contains("request parameter");
    }

    public static boolean authentication(String code, String message) {
        var detail = detail(code, message);
        return detail.contains("authentication_error")
                || detail.contains("authentication failed")
                || detail.contains("permission_error")
                || detail.contains("unauthorized")
                || detail.contains("forbidden")
                || detail.contains("鉴权")
                || detail.contains("认证失败")
                || detail.contains("无权限")
                || detail.contains("权限不足");
    }

    public static boolean modelMissing(String code, String message) {
        var detail = detail(code, message);
        return detail.contains("model_not_found")
                || detail.contains("model not found")
                || detail.contains("model_not_exist")
                || detail.contains("unsupported model")
                || detail.contains("模型不存在")
                || detail.contains("模型不可用")
                || detail.contains("模型下线");
    }

    public static boolean rateLimited(String code, String message) {
        var detail = detail(code, message);
        return detail.contains("429")
                || detail.contains("too many requests")
                || detail.contains("rate limit")
                || detail.contains("ratelimit")
                || detail.contains("throttl")
                || detail.contains("limit exceeded")
                || detail.contains("concurrent")
                || detail.contains("请求过于频繁")
                || detail.contains("并发")
                || detail.contains("限流");
    }

    public static boolean timeoutOrConnectionFailure(String code, String message) {
        var detail = detail(code, message);
        return detail.contains("timeout")
                || detail.contains("timed out")
                || detail.contains("deadline exceeded")
                || detail.contains("connection reset")
                || detail.contains("connection refused")
                || detail.contains("connect exception")
                || detail.contains("network")
                || detail.contains("超时")
                || detail.contains("连接异常")
                || detail.contains("网络异常");
    }

    public static boolean temporaryUnavailable(String code, String message) {
        var detail = detail(code, message);
        return detail.contains("temporarily unavailable")
                || detail.contains("service unavailable")
                || detail.contains("bad gateway")
                || detail.contains("gateway timeout");
    }

    public static Integer httpStatus(Throwable error) {
        var current = error;
        for (var depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (current instanceof ApiException api) {
                return api.getStatusCode().value();
            }
            if (current instanceof HttpException http) {
                return http.statusCode();
            }
            if (current instanceof com.alibaba.dashscope.exception.ApiException sdk
                    && sdk.getStatus() != null) {
                return sdk.getStatus().getStatusCode();
            }
            var status = httpStatus(current.getMessage());
            if (status != null) {
                return status;
            }
            current = current.getCause();
        }
        return null;
    }

    public static Integer httpStatus(String message) {
        if (!StringUtils.hasText(message)) {
            return null;
        }
        var matcher = STATUS_PATTERN.matcher(message);
        if (matcher.find()) {
            return Integer.parseInt(matcher.group(1));
        }
        matcher = LOOSE_STATUS_PATTERN.matcher(message);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : null;
    }

    private static String detail(String code, String message) {
        return ((code == null ? "" : code) + " " + (message == null ? "" : message))
                .toLowerCase(Locale.ROOT);
    }
}
