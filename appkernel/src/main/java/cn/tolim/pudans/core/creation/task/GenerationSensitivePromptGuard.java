package cn.tolim.pudans.core.creation.task;

import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.dto.GenerationTaskStartRequest;
import cn.tolim.pudans.infra.utils.Digests;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;

@Slf4j
@Component
public class GenerationSensitivePromptGuard {

    static final String KEY_PREFIX = "pudans:creation:sensitive-prompt:";

    private static final Duration DEFAULT_TTL = Duration.ofMinutes(30);

    private final ReactiveStringRedisTemplate redisTemplate;

    private final Duration ttl;

    @Autowired
    public GenerationSensitivePromptGuard(
            ReactiveStringRedisTemplate redisTemplate,
            @Value("${pudans.creation.sensitive-retry-guard-ttl:30m}") Duration ttl) {
        this.redisTemplate = redisTemplate;
        this.ttl = ttl == null || ttl.isZero() || ttl.isNegative() ? DEFAULT_TTL : ttl;
    }

    // 只检查当前用户、提示词、输入资产、模型、厂商和操作完全一致的组合。
    public Mono<Boolean> blocked(
            RequestIdentity identity, GenerationTaskStartRequest request, String provider) {
        if (identity == null || request == null) {
            return Mono.just(false);
        }
        var key = key(
                identity.ownerId(),
                request.prompt(),
                request.inputAssetIds(),
                request.modelId(),
                provider,
                request.operation());
        return redisTemplate
                .hasKey(key)
                .defaultIfEmpty(false)
                .onErrorResume(error -> {
                    log.warn("读取提示词敏感保护标记失败，按未命中处理", error);
                    return Mono.just(false);
                });
    }

    // 官方确认敏感后写入短期保护标记；Redis 故障不能改变任务失败事实。
    public Mono<Void> mark(GenerationTask task, String provider) {
        if (task == null) {
            return Mono.empty();
        }
        var key = key(
                task.ownerId(),
                task.prompt(),
                task.inputAssetIds(),
                task.modelId(),
                provider,
                task.operation() == null ? null : task.operation().getCode());
        return redisTemplate
                .opsForValue()
                .set(key, "1", ttl)
                .then()
                .onErrorResume(error -> {
                    log.warn("写入提示词敏感保护标记失败", error);
                    return Mono.empty();
                });
    }

    static String key(
            String ownerId,
            String prompt,
            List<String> inputAssetIds,
            UUID modelId,
            String provider,
            String operation) {
        var promptHash = Digests.sha256Hex(prompt == null ? "" : prompt.trim());
        var assets = inputAssetIds == null ? List.<String>of() : inputAssetIds;
        var inputAssetHash = Digests.sha256Hex(assets.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .sorted(Comparator.naturalOrder())
                .reduce("", (left, right) -> left + '\0' + right));
        var composite = String.join(
                "\0",
                ownerId == null ? "" : ownerId,
                promptHash,
                inputAssetHash,
                modelId == null ? "" : modelId.toString(),
                provider == null ? "" : provider.trim().toLowerCase(Locale.ROOT),
                operation == null ? "" : operation.trim().toLowerCase(Locale.ROOT));
        return KEY_PREFIX + Digests.sha256Hex(composite);
    }
}
