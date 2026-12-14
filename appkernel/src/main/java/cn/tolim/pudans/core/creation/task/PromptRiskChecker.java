package cn.tolim.pudans.core.creation.task;

import cn.tolim.pudans.contract.creation.dto.PromptRiskCheckRequest;
import cn.tolim.pudans.contract.creation.dto.PromptRiskCheckResponse;
import cn.tolim.pudans.infra.utils.Digests;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class PromptRiskChecker {

    private static final int NEGATION_WINDOW = 8;

    private static final int CONTEXT_WINDOW = 60;

    private static final int MAX_CACHE_ENTRIES = 2048;

    private final PromptRiskRules rules;

    private final Duration cacheTtl;

    private final ConcurrentHashMap<String, CachedCheck> cache = new ConcurrentHashMap<>();

    private Clock clock = Clock.systemUTC();

    public PromptRiskChecker() {
        this(loadDefaultRules());
    }

    PromptRiskChecker(PromptRiskRules rules) {
        this(rules, rules.cacheTtl(), Clock.systemUTC());
    }

    PromptRiskChecker(PromptRiskRules rules, Duration cacheTtl, Clock clock) {
        this.rules = rules;
        this.cacheTtl = cacheTtl;
        this.clock = clock;
        log.info("提示词风险规则已加载：version={}, rules={}", rules.ruleVersion(), rules.rules().size());
    }

    public PromptRiskCheckResponse check(PromptRiskCheckRequest request) {
        var prompt = request == null || request.prompt() == null ? "" : request.prompt();
        var promptHash = Digests.sha256Hex(prompt.trim());
        var started = System.nanoTime();
        try {
            var key = cacheKey(request, promptHash, rules.ruleVersion());
            var now = clock.instant();
            var cached = cache.get(key);
            if (cached != null && cached.expiresAt().isAfter(now)) {
                log.debug(
                        "提示词风险预检命中缓存：hash={}, categories={}, decision={}, durationMs={}",
                        promptHash,
                        cached.response().categories(),
                        cached.response().decision().getCode(),
                        elapsedMillis(started));
                return cached.response();
            }
            var response = evaluate(request, prompt, promptHash, now);
            cache.put(key, new CachedCheck(response, response.expiresAt()));
            evictExpired(now);
            log.debug(
                    "提示词风险预检完成：hash={}, categories={}, decision={}, durationMs={}",
                    promptHash,
                    response.categories(),
                    response.decision().getCode(),
                    elapsedMillis(started));
            return response;
        } catch (RuntimeException error) {
            log.warn(
                    "提示词风险预检失败，按通过处理：hash={}, decision=pass, durationMs={}",
                    promptHash,
                    elapsedMillis(started),
                    error);
            return pass(promptHash, clock.instant().plus(cacheTtl));
        }
    }

    private PromptRiskCheckResponse evaluate(
            PromptRiskCheckRequest request, String prompt, String promptHash, Instant now) {
        var normalized = PromptTextNormalizer.normalize(prompt);
        var mediaType = PromptTextNormalizer.lower(request == null ? null : request.mediaType());
        var operation = PromptTextNormalizer.lower(request == null ? null : request.operation());
        var provider = PromptTextNormalizer.lower(request == null ? null : request.provider());
        var categories = new LinkedHashSet<String>();
        var reasons = new LinkedHashSet<String>();
        var suggestions = new LinkedHashSet<String>();
        var spans = new ArrayList<PromptRiskCheckResponse.Span>();
        var seen = new HashSet<String>();
        for (var rule : rules.rules()) {
            if (!matches(rule.mediaTypes(), mediaType)
                    || !matches(rule.operations(), operation)
                    || !matches(rule.providers(), provider)) {
                continue;
            }
            var hit = false;
            for (var keyword : rule.keywords()) {
                var from = 0;
                while (from < normalized.text().length()) {
                    var start = normalized.text().indexOf(keyword, from);
                    if (start < 0) {
                        break;
                    }
                    var end = start + keyword.length();
                    if (!ignored(normalized, rule, start, end)) {
                        hit |= addSpan(spans, seen, rule, normalized, prompt, start, end);
                    }
                    from = end;
                }
            }
            for (var pattern : rule.patterns()) {
                hit |= matchesPattern(spans, seen, rule, normalized, prompt, pattern);
            }
            if (hit) {
                categories.add(rule.category());
                reasons.add("命中「" + rule.label() + "」风险类别");
                suggestions.addAll(rule.suggestions());
            }
        }
        if (spans.isEmpty()) {
            return pass(promptHash, now.plus(cacheTtl));
        }
        return new PromptRiskCheckResponse(
                PromptRiskCheckResponse.Decision.WARNING,
                List.copyOf(categories),
                List.copyOf(spans),
                List.copyOf(reasons),
                List.copyOf(suggestions),
                promptHash,
                UUID.randomUUID(),
                now.plus(cacheTtl),
                rules.ruleVersion());
    }

    private boolean matchesPattern(
            List<PromptRiskCheckResponse.Span> spans,
            Set<String> seen,
            PromptRiskRules.Rule rule,
            PromptTextNormalizer.Normalized normalized,
            String prompt,
            java.util.regex.Pattern pattern) {
        Matcher matcher = pattern.matcher(normalized.text());
        var hit = false;
        while (matcher.find()) {
            if (matcher.start() == matcher.end() || ignored(normalized, rule, matcher.start(), matcher.end())) {
                continue;
            }
            hit |= addSpan(spans, seen, rule, normalized, prompt, matcher.start(), matcher.end());
        }
        return hit;
    }

    private static boolean addSpan(
            List<PromptRiskCheckResponse.Span> spans,
            Set<String> seen,
            PromptRiskRules.Rule rule,
            PromptTextNormalizer.Normalized normalized,
            String prompt,
            int start,
            int end) {
        if (end > normalized.originalIndexes().length) {
            return false;
        }
        var originalStart = normalized.originalIndexes()[start];
        var originalEnd = normalized.originalIndexes()[end - 1] + 1;
        var key = rule.id() + '|' + originalStart + '|' + originalEnd;
        if (!seen.add(key)) {
            return false;
        }
        spans.add(new PromptRiskCheckResponse.Span(
                rule.category(),
                rule.id(),
                originalStart,
                originalEnd,
                prompt.substring(originalStart, originalEnd)));
        return true;
    }

    private boolean ignored(
            PromptTextNormalizer.Normalized normalized, PromptRiskRules.Rule rule, int start, int end) {
        var prefixStart = Math.max(0, start - NEGATION_WINDOW);
        var prefix = normalized.text().substring(prefixStart, start);
        for (var negation : rules.negations()) {
            if (prefix.contains(negation)) {
                return true;
            }
        }
        var contextStart = Math.max(0, start - CONTEXT_WINDOW);
        var contextEnd = Math.min(normalized.text().length(), end + CONTEXT_WINDOW);
        var context = normalized.text().substring(contextStart, contextEnd);
        for (var allowed : rule.allowContexts()) {
            if (context.contains(allowed)) {
                return true;
            }
        }
        if (rule.requiredContexts().isEmpty()) {
            return false;
        }
        for (var required : rule.requiredContexts()) {
            if (context.contains(required)) {
                return false;
            }
        }
        return true;
    }

    private static boolean matches(List<String> expected, String actual) {
        return expected.isEmpty() || expected.contains(actual);
    }

    private PromptRiskCheckResponse pass(String promptHash, Instant expiresAt) {
        return new PromptRiskCheckResponse(
                PromptRiskCheckResponse.Decision.PASS,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                promptHash,
                UUID.randomUUID(),
                expiresAt,
                rules.ruleVersion());
    }

    private void evictExpired(Instant now) {
        cache.values().removeIf(entry -> !entry.expiresAt().isAfter(now));
        if (cache.size() < MAX_CACHE_ENTRIES) {
            return;
        }
        var iterator = cache.keySet().iterator();
        if (iterator.hasNext()) {
            cache.remove(iterator.next());
        }
    }

    static String cacheKey(PromptRiskCheckRequest request, String promptHash, String ruleVersion) {
        return String.join(
                "|",
                promptHash,
                value(request == null ? null : request.mediaType()),
                value(request == null ? null : request.operation()),
                value(request == null ? null : request.modelId()),
                value(request == null ? null : request.provider()),
                ruleVersion);
    }

    private static String value(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static long elapsedMillis(long started) {
        return (System.nanoTime() - started) / 1_000_000L;
    }

    private static PromptRiskRules loadDefaultRules() {
        try {
            return PromptRiskRules.loadDefault();
        } catch (RuntimeException error) {
            log.error("无法加载提示词风险规则，预检将按通过处理", error);
            return PromptRiskRules.unavailable();
        }
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    int cacheSize() {
        return cache.size();
    }

    private record CachedCheck(PromptRiskCheckResponse response, Instant expiresAt) {}
}
