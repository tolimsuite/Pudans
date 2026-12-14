package cn.tolim.pudans.contract.creation.dto;

import com.fasterxml.jackson.annotation.JsonValue;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record PromptRiskCheckResponse(
        Decision decision,
        List<String> categories,
        List<Span> spans,
        List<String> reasons,
        List<String> suggestions,
        String promptHash,
        UUID checkId,
        Instant expiresAt,
        String ruleVersion) {

    public PromptRiskCheckResponse {
        categories = categories == null ? List.of() : List.copyOf(categories);
        spans = spans == null ? List.of() : List.copyOf(spans);
        reasons = reasons == null ? List.of() : List.copyOf(reasons);
        suggestions = suggestions == null ? List.of() : List.copyOf(suggestions);
    }

    public enum Decision {
        PASS("pass"),
        WARNING("warning");

        private final String code;

        Decision(String code) {
            this.code = code;
        }

        @JsonValue
        public String getCode() {
            return code;
        }
    }

    public record Span(String category, String ruleId, int start, int end, String text) {}
}
