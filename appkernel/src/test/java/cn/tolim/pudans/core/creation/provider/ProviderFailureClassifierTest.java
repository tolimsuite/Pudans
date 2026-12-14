package cn.tolim.pudans.core.creation.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class ProviderFailureClassifierTest {

    @Test
    void classifiesEverySensitiveSignalAsTheStableGenerationError() {
        var codes = List.of(
                "1026",
                "new_sensitive",
                "input_sensitive",
                "input text sensitive",
                "generation-input-sensitive",
                "agent-input-sensitive",
                "content_filtered",
                "content_filter");
        for (var code : codes) {
            var classification = ProviderFailureClassifier.classify(
                    code,
                    "provider rejected the request",
                    "dashscope",
                    null,
                    ProviderFailureClassifier.Stage.SUBMIT);

            assertThat(classification.kind()).isEqualTo(ProviderFailureClassifier.Kind.SENSITIVE);
            assertThat(classification.errorCode()).isEqualTo(ProviderFailureClassifier.SENSITIVE_CODE);
            assertThat(classification.errorMessage()).isEqualTo(ProviderFailureClassifier.SENSITIVE_MESSAGE);
        }
    }

    @Test
    void classifiesFourHundredAndTerminalSignalsAsNonRetryable() {
        for (var status : List.of(400, 401, 403, 404, 422)) {
            assertThat(classify("provider-error", "request failed", status).retryForbidden()).isTrue();
        }
        assertThat(ProviderFailureClassifier.classify(
                        null,
                        "invalid_request_error: parameter missing",
                        "dashscope",
                        null,
                        ProviderFailureClassifier.Stage.SUBMIT)
                .errorCode())
                .isEqualTo(ProviderFailureClassifier.INVALID_REQUEST_CODE);
        assertThat(ProviderFailureClassifier.classify(
                        null,
                        "model not found",
                        "dashscope",
                        null,
                        ProviderFailureClassifier.Stage.SUBMIT)
                .errorCode())
                .isEqualTo(ProviderFailureClassifier.MODEL_NOT_FOUND_CODE);
        assertThat(ProviderFailureClassifier.classify(
                        null,
                        "authentication failed",
                        "dashscope",
                        null,
                        ProviderFailureClassifier.Stage.SUBMIT)
                .errorCode())
                .isEqualTo(ProviderFailureClassifier.AUTHENTICATION_CODE);
    }

    @Test
    void keepsOnlyTemporaryProviderFailuresRetryable() {
        for (var status : List.of(429, 500, 502, 503, 504)) {
            assertThat(classify("provider-error", "request failed", status).retryable()).isTrue();
        }
        assertThat(ProviderFailureClassifier.classify(
                        null,
                        "request timed out",
                        "dashscope",
                        null,
                        ProviderFailureClassifier.Stage.SUBMIT)
                .retryable())
                .isTrue();
        assertThat(ProviderFailureClassifier.classify(
                        null,
                        "connection reset",
                        "dashscope",
                        null,
                        ProviderFailureClassifier.Stage.POLL)
                .retryable())
                .isTrue();
    }

    @Test
    void sanitizesRawProviderJsonAndUnknownErrors() {
        var classification = ProviderFailureClassifier.classify(
                "generation-task-failed",
                "{\"error\":{\"message\":\"upstream secret\"}}",
                "dashscope",
                null,
                ProviderFailureClassifier.Stage.SUBMIT);

        assertThat(classification.kind()).isEqualTo(ProviderFailureClassifier.Kind.UNKNOWN);
        assertThat(classification.errorMessage()).doesNotContain("{", "upstream secret");
    }

    @Test
    void retryForbiddenDoesNotTreatUnknownFailuresAsProvenTerminal() {
        assertThat(ProviderFailureClassifier.retryForbidden("provider-failed", "unexpected failure"))
                .isFalse();
        assertThat(ProviderFailureClassifier.retryForbidden(
                        ProviderFailureClassifier.SENSITIVE_CODE,
                        ProviderFailureClassifier.SENSITIVE_MESSAGE))
                .isTrue();
    }

    @Test
    void keepsLocalInputFailuresManuallyRetryable() {
        assertThat(ProviderFailureClassifier.retryForbidden(
                        MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_CODE,
                        MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_MESSAGE))
                .isFalse();
    }

    private static ProviderFailureClassifier.Classification classify(
            String code, String message, int status) {
        return ProviderFailureClassifier.classify(
                code,
                message,
                "dashscope",
                status,
                ProviderFailureClassifier.Stage.SUBMIT);
    }
}
