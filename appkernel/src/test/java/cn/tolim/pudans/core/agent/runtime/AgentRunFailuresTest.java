package cn.tolim.pudans.core.agent.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import cn.tolim.pudans.contract.agent.AgentRun;
import dev.langchain4j.exception.AuthenticationException;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.exception.ModelNotFoundException;
import dev.langchain4j.exception.RateLimitException;
import dev.langchain4j.exception.TimeoutException;
import dev.langchain4j.exception.UnresolvedModelServerException;
import dev.langchain4j.model.anthropic.internal.api.AnthropicStreamingException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AgentRunFailuresTest {

    private static final String SENSITIVE_PROVIDER_PAYLOAD =
            """
            {"error":{"message":"input new_sensitive (1026)","type":"invalid_request_error"},"request_id":"request-sensitive-1","type":"error"}
            """;

    @Test
    void mapsHttpProviderRejectionToSensitiveInputError() {
        var failure = AgentRunFailures.from(
                new InvalidRequestException(new HttpException(400, SENSITIVE_PROVIDER_PAYLOAD)));

        assertThat(failure.code()).isEqualTo("agent-input-sensitive");
        assertThat(failure.message()).isEqualTo(AgentRunFailures.SENSITIVE_INPUT_MESSAGE);
        assertThat(failure.requestId()).isEqualTo("request-sensitive-1");
    }

    @Test
    void mapsAnthropicStreamingRejectionToSensitiveInputError() {
        var failure = AgentRunFailures.from(
                new AnthropicStreamingException("input new_sensitive (1026)", "invalid_request_error"));

        assertThat(failure.code()).isEqualTo("agent-input-sensitive");
        assertThat(failure.message()).isEqualTo(AgentRunFailures.SENSITIVE_INPUT_MESSAGE);
    }

    @Test
    void mapsOtherAnthropicInvalidRequestsToGenericChineseMessage() {
        var failure = AgentRunFailures.from(
                new AnthropicStreamingException("context length exceeded", "invalid_request_error"));

        assertThat(failure.code()).isEqualTo("agent-provider-request-invalid");
        assertThat(failure.message()).isEqualTo("模型服务拒绝了本轮请求，请调整输入后重试。");
    }

    @Test
    void doesNotMisclassifyAuthenticationFailuresAsInvalidRequests() {
        var failure = AgentRunFailures.from(
                new AuthenticationException(new HttpException(
                        401,
                        """
                        {"error":{"code":"invalid_api_key","message":"Incorrect API key provided","type":"invalid_request_error"}}
                        """)));

        assertThat(failure.code()).isEqualTo("agent-provider-authentication-failed");
        assertThat(failure.message()).isEqualTo("模型服务认证失败，请联系管理员检查渠道凭据。");
    }

    @Test
    void mapsTypedProviderFailuresBeforeTheirHttpCauses() {
        assertThat(AgentRunFailures.from(new RateLimitException(new HttpException(429, "{}"))).code())
                .isEqualTo("agent-provider-rate-limited");
        assertThat(AgentRunFailures.from(new ModelNotFoundException(new HttpException(404, "{}"))).code())
                .isEqualTo("agent-provider-model-not-found");
        assertThat(AgentRunFailures.from(new TimeoutException(new HttpException(408, "{}"))).code())
                .isEqualTo("agent-provider-timeout");
        assertThat(AgentRunFailures.from(new UnresolvedModelServerException("unresolved host")).code())
                .isEqualTo("agent-provider-unreachable");
    }

    @Test
    void sanitizesStoredRawProviderFailuresBeforeTheyReachClients() {
        var run = run("failed", "agent-runtime-failed", SENSITIVE_PROVIDER_PAYLOAD);

        var sanitized = AgentRunFailures.sanitize(run);

        assertThat(sanitized.errorCode()).isEqualTo("agent-input-sensitive");
        assertThat(sanitized.errorMessage()).isEqualTo(AgentRunFailures.SENSITIVE_INPUT_MESSAGE);
        assertThat(sanitized.errorMessage()).doesNotContain("invalid_request_error", "request_id", "new_sensitive");
    }

    @Test
    void preservesExistingStableApiErrors() {
        var run = run("failed", "agent-run-timeout", "Agent 执行超过 90 秒，已中止任务。");

        assertThat(AgentRunFailures.sanitize(run)).isSameAs(run);
    }

    @Test
    void recognizesStoredSensitiveInputFailuresForHistoryFiltering() {
        assertThat(AgentRunFailures.sensitiveInput(
                        "agent-input-sensitive", AgentRunFailures.SENSITIVE_INPUT_MESSAGE))
                .isTrue();
        assertThat(AgentRunFailures.sensitiveInput(null, SENSITIVE_PROVIDER_PAYLOAD))
                .isTrue();
        assertThat(AgentRunFailures.sensitiveInput("agent-provider-failed", "模型服务调用失败"))
                .isFalse();
    }

    private static AgentRun run(String status, String errorCode, String errorMessage) {
        var now = Instant.now();
        return new AgentRun(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                status,
                UUID.randomUUID(),
                "chat",
                null,
                List.of(),
                null,
                true,
                false,
                errorCode,
                errorMessage,
                now,
                now,
                now);
    }
}
