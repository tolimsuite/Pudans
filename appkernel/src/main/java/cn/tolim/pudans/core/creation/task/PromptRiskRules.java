package cn.tolim.pudans.core.creation.task;

import cn.tolim.pudans.infra.utils.PudansUtils;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.Yaml;

// 规则文件是提示词预检的版本化来源，调整规则不需要改编译代码。
final class PromptRiskRules {

    static final String DEFAULT_LOCATION = "config/prompt-risk/prompt-risk-rules.yaml";

    private static final Duration DEFAULT_CACHE_TTL = Duration.ofSeconds(120);

    private final String ruleVersion;

    private final Duration cacheTtl;

    private final List<String> negations;

    private final List<Rule> rules;

    PromptRiskRules(
            String ruleVersion,
            Duration cacheTtl,
            List<String> negations,
            List<Rule> rules) {
        this.ruleVersion = ruleVersion;
        this.cacheTtl = cacheTtl;
        this.negations = negations;
        this.rules = rules;
    }

    static PromptRiskRules loadDefault() {
        return fromYaml(PudansUtils.readClassPathResourceAsString(DEFAULT_LOCATION));
    }

    static PromptRiskRules unavailable() {
        return new PromptRiskRules("unavailable", DEFAULT_CACHE_TTL, List.of(), List.of());
    }

    String ruleVersion() {
        return ruleVersion;
    }

    Duration cacheTtl() {
        return cacheTtl;
    }

    List<String> negations() {
        return negations;
    }

    List<Rule> rules() {
        return rules;
    }

    @SuppressWarnings("unchecked")
    static PromptRiskRules fromYaml(String yaml) {
        var document = (Map<String, Object>) new Yaml().load(yaml);
        if (document == null) {
            throw new IllegalArgumentException("提示词风险规则文件为空。");
        }
        var ruleVersion = text(document.get("ruleVersion"));
        if (ruleVersion == null) {
            throw new IllegalArgumentException("提示词风险规则缺少 ruleVersion。");
        }
        var ttlSeconds = number(document.get("cacheTtlSeconds"), DEFAULT_CACHE_TTL.toSeconds());
        var negations = tokens(document.get("negations"));
        var rules = new ArrayList<Rule>();
        for (var item : values(document.get("rules"))) {
            if (!(item instanceof Map<?, ?> raw)) {
                continue;
            }
            var map = (Map<String, Object>) raw;
            var id = text(map.get("id"));
            var category = text(map.get("category"));
            var label = text(map.get("label"));
            if (id == null || category == null || label == null) {
                throw new IllegalArgumentException("提示词风险规则缺少 id、category 或 label。");
            }
            rules.add(new Rule(
                    id,
                    category,
                    label,
                    tokens(map.get("keywords")),
                    patterns(map.get("patterns")),
                    tokens(map.get("allowContexts")),
                    tokens(map.get("requiredContexts")),
                    texts(map.get("suggestions")),
                    lowerTokens(map.get("mediaTypes")),
                    lowerTokens(map.get("operations")),
                    lowerTokens(map.get("providers"))));
        }
        if (rules.isEmpty()) {
            throw new IllegalArgumentException("提示词风险规则文件没有有效规则。");
        }
        return new PromptRiskRules(
                ruleVersion,
                Duration.ofSeconds(Math.max(1L, ttlSeconds)),
                negations,
                List.copyOf(rules));
    }

    private static List<String> tokens(Object value) {
        return values(value).stream()
                .map(PromptRiskRules::text)
                .filter(item -> item != null)
                .map(PromptTextNormalizer::normalizeToken)
                .filter(item -> !item.isEmpty())
                .toList();
    }

    private static List<String> lowerTokens(Object value) {
        return values(value).stream()
                .map(PromptRiskRules::text)
                .filter(item -> item != null)
                .map(PromptTextNormalizer::lower)
                .filter(item -> !item.isEmpty())
                .toList();
    }

    private static List<String> texts(Object value) {
        return values(value).stream()
                .map(PromptRiskRules::text)
                .filter(item -> item != null)
                .toList();
    }

    private static List<Pattern> patterns(Object value) {
        return values(value).stream()
                .map(PromptRiskRules::text)
                .filter(item -> item != null)
                .map(item -> Pattern.compile(item, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE))
                .toList();
    }

    private static List<?> values(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        var text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }

    private static long number(Object value, long fallback) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    record Rule(
            String id,
            String category,
            String label,
            List<String> keywords,
            List<Pattern> patterns,
            List<String> allowContexts,
            List<String> requiredContexts,
            List<String> suggestions,
            List<String> mediaTypes,
            List<String> operations,
            List<String> providers) {}
}
