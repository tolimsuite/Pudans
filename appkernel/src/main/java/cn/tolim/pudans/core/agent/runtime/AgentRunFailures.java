package cn.tolim.pudans.core.agent.runtime;

import cn.tolim.pudans.contract.agent.AgentRun;
import cn.tolim.pudans.contract.agent.dto.AgentRunEvent;
import cn.tolim.pudans.core.ai.gateway.ProviderFailureSignals;
import cn.tolim.pudans.infra.contract.utils.JsonUtils;
import cn.tolim.pudans.infra.exception.ApiException;
import com.fasterxml.jackson.core.type.TypeReference;
import dev.langchain4j.exception.AuthenticationException;
import dev.langchain4j.exception.ContentFilteredException;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.exception.LangChain4jException;
import dev.langchain4j.exception.ModelNotFoundException;
import dev.langchain4j.exception.RateLimitException;
import dev.langchain4j.exception.TimeoutException;
import dev.langchain4j.exception.UnresolvedModelServerException;
import dev.langchain4j.model.anthropic.internal.api.AnthropicStreamingException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.util.StringUtils;

final class AgentRunFailures {

    static final String SENSITIVE_INPUT_MESSAGE =
            "模型服务判定本轮输入内容包含敏感内容，已停止生成。请调整提问，或关闭联网搜索后重试。";

    private static final String INVALID_REQUEST_MESSAGE = "模型服务拒绝了本轮请求，请调整输入后重试。";

    private static final String AUTHENTICATION_FAILED_MESSAGE = "模型服务认证失败，请联系管理员检查渠道凭据。";

    private static final String MODEL_NOT_FOUND_MESSAGE = "当前模型不可用，请切换模型后重试。";

    private static final String RATE_LIMITED_MESSAGE = "模型服务请求过于频繁或额度不足，请稍后重试。";

    private static final String TIMEOUT_MESSAGE = "模型服务响应超时，请稍后重试。";

    private static final String UNREACHABLE_MESSAGE = "模型服务地址无法解析，请联系管理员检查渠道配置。";

    private static final String PROVIDER_FAILED_MESSAGE = "模型服务调用失败，请稍后重试。";

    private static final String RUNTIME_FAILED_MESSAGE = "Agent 处理失败，请稍后重试。";

    private static final TypeReference<Map<String, Object>> OBJECT_TYPE = new TypeReference<>() {};

    private AgentRunFailures() {}

    static Failure from(Throwable error) {
        if (error instanceof ApiException api) {
            return new Failure(
                    api.getCode(),
                    StringUtils.hasText(api.getReason()) ? api.getReason() : RUNTIME_FAILED_MESSAGE,
                    null);
        }

        var invalidRequest = false;
        var providerFailure = false;
        var sensitiveInput = false;
        var authenticationFailed = false;
        var modelNotFound = false;
        var rateLimited = false;
        var timedOut = false;
        var unreachable = false;
        String requestId = null;
        for (var current = error; current != null; current = current.getCause()) {
            sensitiveInput |= current instanceof ContentFilteredException;
            invalidRequest |= current instanceof InvalidRequestException;
            authenticationFailed |= current instanceof AuthenticationException;
            modelNotFound |= current instanceof ModelNotFoundException;
            rateLimited |= current instanceof RateLimitException;
            timedOut |= current instanceof TimeoutException;
            unreachable |= current instanceof UnresolvedModelServerException;
            var providerType = "";
            if (current instanceof AnthropicStreamingException anthropic) {
                providerType = textValue(anthropic.type());
                providerFailure = true;
            }
            if (current instanceof HttpException http) {
                authenticationFailed |= http.statusCode() == 401 || http.statusCode() == 403;
                modelNotFound |= http.statusCode() == 404;
                timedOut |= http.statusCode() == 408;
                rateLimited |= http.statusCode() == 429;
                invalidRequest |= http.statusCode() >= 400
                        && http.statusCode() < 500
                        && http.statusCode() != 401
                        && http.statusCode() != 403
                        && http.statusCode() != 404
                        && http.statusCode() != 408
                        && http.statusCode() != 429;
            }
            providerFailure |= current instanceof LangChain4jException;
            var message = current.getMessage();
            if (!StringUtils.hasText(message)) {
                continue;
            }
            var normalized = message.toLowerCase(Locale.ROOT);
            invalidRequest |= normalized.contains("invalid_request_error");
            providerFailure |= normalized.startsWith("{") || normalized.contains("\"error\"");
            var payload = jsonObject(message);
            var values = errorValues(payload);
            var type = firstText(providerType, textValue(values.get("type")));
            var code = textValue(values.get("code"));
            var detail = textValue(values.get("message"));
            var normalizedDetail = (type + " " + code + " " + detail + " " + message).toLowerCase(Locale.ROOT);
            invalidRequest |= normalizedDetail.contains("invalid_request_error");
            sensitiveInput |= ProviderFailureSignals.sensitiveInput(code, normalizedDetail);
            authenticationFailed |= normalizedDetail.contains("authentication_error")
                    || normalizedDetail.contains("permission_error");
            modelNotFound |= normalizedDetail.contains("not_found_error");
            rateLimited |= normalizedDetail.contains("rate_limit_error");
            timedOut |= normalizedDetail.contains("timeout_error");
            requestId = firstText(
                    requestId,
                    textValue(payload.get("request_id")),
                    textValue(payload.get("requestId")),
                    textValue(values.get("request_id")),
                    textValue(values.get("requestId")));
            providerFailure |= !payload.isEmpty() && !type.isBlank();
        }

        if (authenticationFailed) {
            return new Failure("agent-provider-authentication-failed", AUTHENTICATION_FAILED_MESSAGE, requestId);
        }
        if (modelNotFound) {
            return new Failure("agent-provider-model-not-found", MODEL_NOT_FOUND_MESSAGE, requestId);
        }
        if (rateLimited) {
            return new Failure("agent-provider-rate-limited", RATE_LIMITED_MESSAGE, requestId);
        }
        if (timedOut) {
            return new Failure("agent-provider-timeout", TIMEOUT_MESSAGE, requestId);
        }
        if (unreachable) {
            return new Failure("agent-provider-unreachable", UNREACHABLE_MESSAGE, requestId);
        }
        if (sensitiveInput) {
            return new Failure("agent-input-sensitive", SENSITIVE_INPUT_MESSAGE, requestId);
        }
        if (invalidRequest) {
            return new Failure("agent-provider-request-invalid", INVALID_REQUEST_MESSAGE, requestId);
        }
        if (providerFailure) {
            return new Failure("agent-provider-failed", PROVIDER_FAILED_MESSAGE, requestId);
        }
        return new Failure("agent-runtime-failed", RUNTIME_FAILED_MESSAGE, requestId);
    }

    static AgentRun sanitize(AgentRun run) {
        if (run == null || !"failed".equals(run.status()) || !providerFailureText(run.errorMessage())) {
            return run;
        }
        var failure = fromStored(run.errorCode(), run.errorMessage());
        if (Objects.equals(failure.code(), run.errorCode()) && Objects.equals(failure.message(), run.errorMessage())) {
            return run;
        }
        return new AgentRun(
                run.id(),
                run.sessionId(),
                run.inputMessageId(),
                run.outputMessageId(),
                run.status(),
                run.modelId(),
                run.answerMode(),
                run.reasoning(),
                run.toolIds(),
                run.quotaReservationId(),
                run.providerRequestSent(),
                run.cancelRequested(),
                failure.code(),
                failure.message(),
                run.createdAt(),
                run.startedAt(),
                run.finishedAt());
    }

    static AgentRunEvent sanitize(AgentRunEvent event) {
        if (!AgentRunEvents.RUN_FAILED.equals(event.type())) {
            return event;
        }
        var data = new LinkedHashMap<String, Object>();
        if (event.data() != null) {
            data.putAll(event.data());
        }
        var message = textValue(data.get("errorMessage"));
        if (!providerFailureText(message)) {
            return event;
        }
        var failure = fromStored(textValue(data.get("errorCode")), message);
        data.put("errorCode", failure.code());
        data.put("errorMessage", failure.message());
        return new AgentRunEvent(
                event.eventId(),
                event.seq(),
                event.runId(),
                event.sessionId(),
                event.type(),
                data,
                event.createdAt());
    }

    private static Failure fromStored(String code, String message) {
        if (!providerFailureText(message)) {
            return new Failure(code, message, null);
        }
        var failure = from(new RuntimeException(message));
        return new Failure(failure.code(), failure.message(), failure.requestId());
    }

    static boolean sensitiveInput(String code, String message) {
        if ("agent-input-sensitive".equals(code)) {
            return true;
        }
        return StringUtils.hasText(message)
                && "agent-input-sensitive".equals(fromStored(code, message).code());
    }

    private static boolean providerFailureText(String message) {
        if (!StringUtils.hasText(message)) {
            return false;
        }
        var normalized = message.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("{")
                || normalized.contains("invalid_request_error")
                || normalized.contains("new_sensitive");
    }

    private static Map<String, Object> errorValues(Map<String, Object> payload) {
        if (!(payload.get("error") instanceof Map<?, ?> error)) {
            return payload;
        }
        var values = new LinkedHashMap<String, Object>();
        error.forEach((key, value) -> {
            if (key instanceof String name) {
                values.put(name, value);
            }
        });
        return values;
    }

    private static Map<String, Object> jsonObject(String message) {
        var start = message.indexOf('{');
        var end = message.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return Map.of();
        }
        try {
            return JsonUtils.jsonToObject(message.substring(start, end + 1), OBJECT_TYPE);
        } catch (RuntimeException ignored) {
            return Map.of();
        }
    }

    private static String firstText(String... values) {
        for (var value : values) {
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static String textValue(Object value) {
        return value instanceof String text
                ? text
                : value instanceof Number || value instanceof Boolean ? value.toString() : "";
    }

    record Failure(String code, String message, String requestId) {}
}
