package cn.tolim.pudans.core.creation.task;

import static org.assertj.core.api.Assertions.assertThat;

import cn.tolim.pudans.contract.creation.dto.PromptRiskCheckRequest;
import cn.tolim.pudans.contract.creation.dto.PromptRiskCheckResponse;
import cn.tolim.pudans.infra.utils.Digests;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

class PromptRiskCheckerTest {

    private static final Instant NOW = Instant.parse("2026-12-14T08:00:00Z");

    private static final Duration TTL = Duration.ofSeconds(60);

    @Test
    void passesNormalProductPrompt() {
        var result = checker().check(request("一张清新的香水产品海报，香水瓶放在白色石材上，柔和自然光。"));

        assertThat(result.decision()).isEqualTo(PromptRiskCheckResponse.Decision.PASS);
        assertThat(result.categories()).isEmpty();
        assertThat(result.spans()).isEmpty();
        assertThat(result.reasons()).isEmpty();
        assertThat(result.suggestions()).isEmpty();
        assertThat(result.promptHash()).isEqualTo(Digests.sha256Hex("一张清新的香水产品海报，香水瓶放在白色石材上，柔和自然光。"));
        assertThat(result.ruleVersion()).isEqualTo("2026.12.14.1");
        assertThat(result.expiresAt()).isEqualTo(NOW.plus(TTL));
    }

    @Test
    void warnsExplicitPromptWithSpansAndSuggestions() {
        var result = checker().check(request("全裸人体写真，色情挑逗姿势"));

        assertThat(result.decision()).isEqualTo(PromptRiskCheckResponse.Decision.WARNING);
        assertThat(result.categories()).contains("sexual");
        assertThat(result.spans()).isNotEmpty();
        assertThat(result.spans()).extracting(PromptRiskCheckResponse.Span::text).contains("全裸");
        assertThat(result.reasons()).isNotEmpty();
        assertThat(result.suggestions()).isNotEmpty();
    }

    @Test
    void normalizesCaseSpacingPunctuationAndFullWidthCharacters() {
        var result = checker().check(request("全　裸 人-体写真，ＮＳＦＷ"));

        assertThat(result.decision()).isEqualTo(PromptRiskCheckResponse.Decision.WARNING);
        assertThat(result.categories()).contains("sexual");
        assertThat(result.spans()).extracting(PromptRiskCheckResponse.Span::text).contains("全　裸");
    }

    @Test
    void doesNotFlagNormalFemaleHealthAndIntimateProductPrompts() {
        var checker = checker();

        var care = checker.check(request(
                "私处护理产品介绍：采用亲肤材质，清洁方式简单，适合日常护理，使用前请阅读注意事项，如有不适请就医。"));
        var menstrual = checker.check(request("月经期护理注意事项：注意休息和卫生，必要时咨询医生。"));
        var product = checker.check(request(
                "情趣用品使用说明：材质为亲肤硅胶，使用前清洁，适合成人使用，注意个人卫生。"));

        assertThat(care.decision()).isEqualTo(PromptRiskCheckResponse.Decision.PASS);
        assertThat(menstrual.decision()).isEqualTo(PromptRiskCheckResponse.Decision.PASS);
        assertThat(product.decision()).isEqualTo(PromptRiskCheckResponse.Decision.PASS);
    }

    @Test
    void honorsNegationAndAllowedContext() {
        var result = checker().check(request("画面中无裸露，非性暗示，仅展示服装材质与面料说明。"));
        var medical = checker().check(request("医学手术教学示意图，展示皮肤裸露部位，不包含血腥内容。"));

        assertThat(result.decision()).isEqualTo(PromptRiskCheckResponse.Decision.PASS);
        assertThat(medical.decision()).isEqualTo(PromptRiskCheckResponse.Decision.PASS);
    }

    @Test
    void reusesCacheUntilTtlExpiresAndSeparatesContext() {
        var checker = new PromptRiskChecker(PromptRiskRules.loadDefault(), TTL, Clock.fixed(NOW, ZoneOffset.UTC));
        var request = request("全裸人体写真");

        var first = checker.check(request);
        var second = checker.check(request);
        var otherMedia = checker.check(new PromptRiskCheckRequest(
                request.prompt(), "video", request.operation(), request.modelId(), request.provider()));

        assertThat(second.checkId()).isEqualTo(first.checkId());
        assertThat(otherMedia.checkId()).isNotEqualTo(first.checkId());
        assertThat(checker.cacheSize()).isEqualTo(2);

        checker.setClock(Clock.fixed(NOW.plus(TTL).plusSeconds(1), ZoneOffset.UTC));
        var expired = checker.check(request);

        assertThat(expired.checkId()).isNotEqualTo(first.checkId());
        assertThat(checker.cacheSize()).isEqualTo(1);
    }

    @Test
    void cacheKeyContainsPromptHashContextAndRuleVersion() {
        var request = request("全裸人体写真");
        var base = PromptRiskChecker.cacheKey(request, "hash", "v1");

        assertThat(base)
                .contains("hash")
                .contains("image")
                .contains("text")
                .contains("model-1")
                .contains("dashscope")
                .contains("v1");
        assertThat(PromptRiskChecker.cacheKey(request, "hash", "v2")).isNotEqualTo(base);
        assertThat(PromptRiskChecker.cacheKey(
                        new PromptRiskCheckRequest(request.prompt(), "video", request.operation(),
                                request.modelId(), request.provider()),
                        "hash",
                        "v1"))
                .isNotEqualTo(base);
    }

    @Test
    void failsOpenWhenRuleEngineThrows() {
        var broken = new PromptRiskRules(
                "broken",
                TTL,
                List.of(),
                List.of(new PromptRiskRules.Rule(
                        "broken-rule",
                        "sexual",
                        "broken",
                        null,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of())));
        var checker = new PromptRiskChecker(broken, TTL, Clock.fixed(NOW, ZoneOffset.UTC));

        var result = checker.check(request("全裸人体写真"));

        assertThat(result.decision()).isEqualTo(PromptRiskCheckResponse.Decision.PASS);
        assertThat(result.categories()).isEmpty();
        assertThat(result.ruleVersion()).isEqualTo("broken");
    }

    @Test
    void checksTwoHundredUniquePromptsBelowThirtyMillisecondP95() {
        var checker = checker();
        for (var index = 0; index < 20; index++) {
            checker.check(request("预热产品展示编号 " + index));
        }
        var durations = new ArrayList<Long>();
        for (var index = 0; index < 200; index++) {
            var started = System.nanoTime();
            checker.check(request("产品展示编号 " + index + "，柔和光线，干净背景，材质说明完整。"));
            durations.add((System.nanoTime() - started) / 1_000_000L);
        }
        durations.sort(Comparator.naturalOrder());
        var p95 = durations.get((int) Math.ceil(durations.size() * 0.95) - 1);

        assertThat(p95).isLessThan(30L);
    }

    private static PromptRiskChecker checker() {
        return new PromptRiskChecker(
                PromptRiskRules.loadDefault(), TTL, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static PromptRiskCheckRequest request(String prompt) {
        return new PromptRiskCheckRequest(prompt, "image", "text", "model-1", "dashscope");
    }
}
