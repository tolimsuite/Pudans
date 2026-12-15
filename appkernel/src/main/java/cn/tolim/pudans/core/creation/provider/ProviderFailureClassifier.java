package cn.tolim.pudans.core.creation.provider;

import cn.tolim.pudans.core.ai.gateway.ProviderFailureSignals;
import cn.tolim.pudans.core.ai.gateway.ProviderRetryAfter;
import cn.tolim.pudans.infra.exception.ApiException;
import java.time.Duration;
import java.util.Locale;
import org.springframework.util.StringUtils;

// 把失败收敛为敏感、终态、本地、可重试或未知，自动重试只允许可重试类通过。
public final class ProviderFailureClassifier {

    public static final String SENSITIVE_CODE = "generation-input-sensitive";

    public static final String SENSITIVE_MESSAGE =
            "你输入的提示词或素材包含敏感内容，请修改提示词或更换输入素材后重新创建生成任务。";

    public static final String INVALID_REQUEST_CODE = "generation-provider-request-invalid";

    public static final String INVALID_REQUEST_MESSAGE = "官方服务拒绝了请求参数或内容，请修改后重新生成。";

    public static final String AUTHENTICATION_CODE = "generation-provider-authentication-failed";

    public static final String AUTHENTICATION_MESSAGE = "官方服务认证失败，请联系管理员检查渠道凭据。";

    public static final String MODEL_NOT_FOUND_CODE = "generation-provider-model-not-found";

    public static final String MODEL_NOT_FOUND_MESSAGE = "当前模型不可用，请更换模型后重新创建生成任务。";

    public static final String UNAVAILABLE_CODE = "generation-provider-unavailable";

    public static final String UNAVAILABLE_MESSAGE = "官方服务暂时不可用，请稍后重试。";

    public static final String TIMEOUT_CODE = "generation-provider-timeout";

    public static final String TIMEOUT_MESSAGE = "官方服务响应超时，请稍后重试。";

    public static final String ARCHIVE_FAILED_CODE = "generation-result-archive-failed";

    public static final String ARCHIVE_FAILED_MESSAGE = "生成结果下载或归档失败，稍后重试。";

    private static final String UNKNOWN_CODE = "generation-provider-failed";

    private static final String UNKNOWN_MESSAGE = "官方服务返回了无法处理的错误，请稍后重试。";

    private ProviderFailureClassifier() {}

    public static Classification classify(
            String errorCode, String errorMessage, String provider, Integer httpStatus, Stage stage) {
        if (ProviderFailureSignals.sensitiveInput(errorCode, errorMessage)) {
            return new Classification(Kind.SENSITIVE, SENSITIVE_CODE, SENSITIVE_MESSAGE);
        }
        if (localInputFailure(errorCode)) {
            return new Classification(
                    Kind.LOCAL,
                    MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_CODE,
                    MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_MESSAGE);
        }
        if (stage == Stage.INTERNAL
                && !ProviderFailureSignals.rateLimited(errorCode, errorMessage)
                && !ProviderFailureSignals.timeoutOrConnectionFailure(errorCode, errorMessage)
                && !ProviderFailureSignals.temporaryUnavailable(errorCode, errorMessage)
                && !transientHttpStatus(httpStatus)) {
            return unknown(errorCode, errorMessage);
        }
        if (ProviderFailureSignals.authentication(errorCode, errorMessage)) {
            return new Classification(Kind.TERMINAL, AUTHENTICATION_CODE, AUTHENTICATION_MESSAGE);
        }
        if (ProviderFailureSignals.modelMissing(errorCode, errorMessage)) {
            return new Classification(Kind.TERMINAL, MODEL_NOT_FOUND_CODE, MODEL_NOT_FOUND_MESSAGE);
        }
        if (ProviderFailureSignals.invalidRequest(errorCode, errorMessage)) {
            return new Classification(Kind.TERMINAL, INVALID_REQUEST_CODE, INVALID_REQUEST_MESSAGE);
        }
        if (ProviderFailureSignals.rateLimited(errorCode, errorMessage)) {
            return new Classification(
                    Kind.RETRYABLE,
                    MediaGenerationGateway.RATE_LIMITED_CODE,
                    MediaGenerationGateway.RATE_LIMITED_MESSAGE);
        }
        if (ProviderFailureSignals.timeoutOrConnectionFailure(errorCode, errorMessage)) {
            return new Classification(Kind.RETRYABLE, TIMEOUT_CODE, TIMEOUT_MESSAGE);
        }
        if (ProviderFailureSignals.temporaryUnavailable(errorCode, errorMessage)) {
            return new Classification(Kind.RETRYABLE, UNAVAILABLE_CODE, UNAVAILABLE_MESSAGE);
        }
        if (httpStatus != null) {
            if (httpStatus == 401 || httpStatus == 403) {
                return new Classification(Kind.TERMINAL, AUTHENTICATION_CODE, AUTHENTICATION_MESSAGE);
            }
            if (httpStatus == 404) {
                return new Classification(Kind.TERMINAL, MODEL_NOT_FOUND_CODE, MODEL_NOT_FOUND_MESSAGE);
            }
            if (httpStatus == 429) {
                return new Classification(
                        Kind.RETRYABLE,
                        MediaGenerationGateway.RATE_LIMITED_CODE,
                        MediaGenerationGateway.RATE_LIMITED_MESSAGE);
            }
            if (httpStatus == 408) {
                return new Classification(Kind.RETRYABLE, TIMEOUT_CODE, TIMEOUT_MESSAGE);
            }
            if (httpStatus >= 400 && httpStatus < 500) {
                return new Classification(Kind.TERMINAL, INVALID_REQUEST_CODE, INVALID_REQUEST_MESSAGE);
            }
            if (httpStatus == 500 || httpStatus == 502 || httpStatus == 503 || httpStatus == 504) {
                return new Classification(Kind.RETRYABLE, UNAVAILABLE_CODE, UNAVAILABLE_MESSAGE);
            }
        }
        return switch (normalizedCode(errorCode)) {
            case MediaGenerationGateway.RATE_LIMITED_CODE -> new Classification(
                    Kind.RETRYABLE,
                    MediaGenerationGateway.RATE_LIMITED_CODE,
                    MediaGenerationGateway.RATE_LIMITED_MESSAGE);
            case ARCHIVE_FAILED_CODE -> new Classification(
                    Kind.RETRYABLE, ARCHIVE_FAILED_CODE, ARCHIVE_FAILED_MESSAGE);
            case "generation-provider-query-failed",
                    "generation-provider-status-unavailable",
                    UNAVAILABLE_CODE,
                    TIMEOUT_CODE -> new Classification(Kind.RETRYABLE, UNAVAILABLE_CODE, UNAVAILABLE_MESSAGE);
            case "ai-provider-request-invalid",
                    INVALID_REQUEST_CODE,
                    AUTHENTICATION_CODE,
                    MODEL_NOT_FOUND_CODE -> new Classification(
                    Kind.TERMINAL,
                    normalizedCode(errorCode),
                    errorMessage(errorCode, errorMessage));
            default -> unknown(errorCode, errorMessage);
        };
    }

    public static Classification classify(Throwable error, String provider, Stage stage) {
        if (error == null) {
            return unknown(null, null);
        }
        var code = errorCode(error);
        var classification = classify(
                code,
                error.getMessage(),
                provider,
                ProviderFailureSignals.httpStatus(error),
                stage);
        if (!classification.retryable()) {
            return classification;
        }
        return classification.withRetryAfter(ProviderRetryAfter.resolve(error));
    }

    public static boolean sensitiveInput(String errorCode, String errorMessage) {
        return ProviderFailureSignals.sensitiveInput(errorCode, errorMessage);
    }

    public static boolean localInputFailure(String errorCode) {
        return MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_CODE.equals(normalizedCode(errorCode));
    }

    public static boolean retryForbidden(String errorCode, String errorMessage) {
        var classification = classify(errorCode, errorMessage, null, null, Stage.RETRY);
        return classification.sensitive() || classification.kind() == Kind.TERMINAL;
    }

    // 自动重试与手动重试共用同一判定，本地输入失败允许修复后重试。
    public static boolean canRetry(Classification classification) {
        return classification.retryable() || classification.kind() == Kind.LOCAL;
    }

    private static Classification unknown(String errorCode, String errorMessage) {
        var code = normalizedCode(errorCode);
        var message = errorMessage(errorCode, errorMessage);
        if (!StringUtils.hasText(code)) {
            code = UNKNOWN_CODE;
        }
        return new Classification(Kind.UNKNOWN, code, message);
    }

    private static String errorCode(Throwable error) {
        if (error instanceof MediaGenerationGateway.Failure failure) {
            return failure.code();
        }
        if (error instanceof ApiException api) {
            return api.getCode();
        }
        if (error instanceof com.alibaba.dashscope.exception.ApiException sdk
                && sdk.getStatus() != null) {
            return sdk.getStatus().getCode();
        }
        return null;
    }

    private static String normalizedCode(String code) {
        return code == null ? "" : code.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean transientHttpStatus(Integer status) {
        return status != null && (status == 408 || status == 429 || status >= 500);
    }

    private static String errorMessage(String errorCode, String errorMessage) {
        if (StringUtils.hasText(errorMessage)
                && !errorMessage.contains("{")
                && !errorMessage.toLowerCase(Locale.ROOT).contains("\"error\"")) {
            return errorMessage.trim();
        }
        var code = normalizedCode(errorCode);
        return code.isEmpty() ? UNKNOWN_MESSAGE : "官方服务返回错误（" + code + "），请稍后重试。";
    }

    public enum Kind {
        SENSITIVE,
        TERMINAL,
        LOCAL,
        RETRYABLE,
        UNKNOWN
    }

    public enum Stage {
        SUBMIT,
        POLL,
        RETRY,
        INTERNAL
    }

    public record Classification(
            Kind kind, String errorCode, String errorMessage, Duration retryAfter) {

        public Classification(Kind kind, String errorCode, String errorMessage) {
            this(kind, errorCode, errorMessage, null);
        }

        public boolean sensitive() {
            return kind == Kind.SENSITIVE;
        }

        public boolean retryable() {
            return kind == Kind.RETRYABLE;
        }

        public boolean retryForbidden() {
            return kind == Kind.SENSITIVE || kind == Kind.TERMINAL;
        }

        public Classification withRetryAfter(Duration value) {
            return new Classification(kind, errorCode, errorMessage, value);
        }
    }
}
