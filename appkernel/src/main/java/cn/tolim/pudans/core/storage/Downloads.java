package cn.tolim.pudans.core.storage;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import cn.tolim.pudans.contract.storage.StorageFile;
import cn.tolim.pudans.contract.storage.StorageFileState;
import cn.tolim.pudans.core.webhook.OutboundRequestValidator;
import cn.tolim.pudans.extension.contract.ApiGroups;
import cn.tolim.pudans.infra.cache.ReactiveRedisCacheStore;
import cn.tolim.pudans.core.storage.driver.StorageCapability;
import cn.tolim.pudans.core.storage.driver.StorageDriverResolver;
import cn.tolim.pudans.core.storage.driver.StorageReadOptions;
import cn.tolim.pudans.core.storage.driver.StorageReadResult;
import cn.tolim.pudans.core.storage.driver.StorageSource;
import cn.tolim.pudans.core.storage.driver.StorageSourceOptions;
import cn.tolim.pudans.core.storage.download.DownloadUrl;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.setting.ParameterGroups;
import cn.tolim.pudans.infra.utils.Digests;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Service
@Slf4j
public class Downloads {

    private static final Duration CACHE_SAFETY = Duration.ofSeconds(30);

    private static final String DOWNLOAD_CACHE_PREFIX = "pudans:storage:download-url:";

    private static final String SOURCE_CACHE_PREFIX = "pudans:storage:source-url:";

    private final FileRecords fileRecords;

    private final StorageDriverResolver driverResolver;

    private final TransferTokens transferTokens;

    private final ParameterGroups parameterGroups;

    private final Policies policies;

    private final OutboundRequestValidator outboundRequestValidator;

    private final ReactiveRedisCacheStore cacheStore;

    // 聚合文件记录、驱动解析与令牌签发依赖。
    public Downloads(
            FileRecords fileRecords,
            StorageDriverResolver driverResolver,
            TransferTokens transferTokens,
            ParameterGroups parameterGroups,
            Policies policies,
            OutboundRequestValidator outboundRequestValidator,
            ReactiveRedisCacheStore cacheStore) {
        this.fileRecords = fileRecords;
        this.driverResolver = driverResolver;
        this.transferTokens = transferTokens;
        this.parameterGroups = parameterGroups;
        this.policies = policies;
        this.outboundRequestValidator = outboundRequestValidator;
        this.cacheStore = cacheStore;
    }

    // 生成受令牌保护且有效期受限的下载地址。
    public Mono<DownloadUrl> downloadUrl(String fileId, Duration requestedTtl) {
        return fileRecords.get(fileId).flatMap(file -> {
            ensureActive(file);
            return parameterGroups
                    .getStorage()
                    .flatMap(settings -> {
                        var defaultTtl = Duration.ofSeconds(
                                settings.getDownloadTokenTtlSeconds() == null
                                        ? 300
                                        : settings.getDownloadTokenTtlSeconds());
                        var ttl = requestedTtl == null
                                        || requestedTtl.isZero()
                                        || requestedTtl.isNegative()
                                ? defaultTtl
                                : requestedTtl;
                        if (ttl.compareTo(defaultTtl) > 0) {
                            ttl = defaultTtl;
                        }
                        return cachedDownloadUrl(fileId, ttl);
                    });
        });
    }

    // 下载地址在有效期安全窗口内复用，避免刷新时反复签发。
    private Mono<DownloadUrl> cachedDownloadUrl(String fileId, Duration ttl) {
        var key = DOWNLOAD_CACHE_PREFIX + fileId + ":" + ttl.toSeconds();
        return cacheStore
                .get(key)
                .onErrorResume(error -> Mono.empty())
                .flatMap(value -> Mono.justOrEmpty(parseDownloadUrl(value)))
                .switchIfEmpty(Mono.defer(() -> issueDownloadUrl(fileId, ttl)
                        .flatMap(url -> cacheDownloadUrl(key, url).thenReturn(url))));
    }

    // 生成新的下载令牌与代理地址。
    private Mono<DownloadUrl> issueDownloadUrl(String fileId, Duration ttl) {
        var expiresAt = Instant.now().plus(ttl);
        var token = transferTokens.signDownload(fileId, ttl);
        var url = ApiGroups.API_PREFIX
                + "/storagefiles/"
                + fileId
                + "/content?token="
                + token;
        return Mono.just(new DownloadUrl(url, expiresAt));
    }

    // 缓存下载地址并在过期前留出安全余量。
    private Mono<Void> cacheDownloadUrl(String key, DownloadUrl url) {
        var ttl = cacheTtl(url.expiresAt());

        if (ttl.isZero() || ttl.isNegative()) {
            return Mono.empty();
        }

        var value = url.url() + "\u0000" + url.expiresAt();
        return cacheStore
                .put(key, value, ttl)
                .onErrorResume(error -> Mono.empty());
    }

    // 解析缓存的下载地址，过期或损坏时视为未命中。
    private static DownloadUrl parseDownloadUrl(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        var separator = value.indexOf('\u0000');
        if (separator <= 0 || separator == value.length() - 1) {
            return null;
        }
        try {
            var expiresAt = Instant.parse(value.substring(separator + 1));
            return expiresAt.isAfter(Instant.now().plus(CACHE_SAFETY))
                    ? new DownloadUrl(value.substring(0, separator), expiresAt)
                    : null;
        } catch (RuntimeException error) {
            return null;
        }
    }

    // 读取文件内容前先校验文件可读。
    public Mono<StorageReadResult> open(String fileId, StorageReadOptions options) {
        return fileRecords.get(fileId).flatMap(file -> {
            ensureActive(file);
            return driverResolver
                    .driver(file.getSpec().getPolicy())
                    .flatMap(driver -> driver.get(file.getSpec().getStorageKey(), options));
        });
    }

    // 仅在策略允许且驱动支持时返回预签名直链。
    public Mono<StorageSource> sourceUrl(String fileId, StorageSourceOptions options) {
        return fileRecords.get(fileId).flatMap(file -> {
            ensureActive(file);
            var key = sourceCacheKey(fileId, options);
            return cacheStore
                    .get(key)
                    .onErrorResume(error -> Mono.empty())
                    .flatMap(value -> Mono.justOrEmpty(parseSourceUrl(value)))
                    .switchIfEmpty(Mono.defer(() -> loadSourceUrl(file, options)
                            .flatMap(source -> cacheSourceUrl(key, source).thenReturn(source))));
        });
    }

    // 仅在策略允许且驱动支持时生成并缓存存储直链。
    private Mono<StorageSource> loadSourceUrl(StorageFile file, StorageSourceOptions options) {
        return policies.get(file.getSpec().getPolicy()).flatMap(policy -> {
            if (policy.getSpec().isProxyDownload()) {
                return Mono.empty();
            }
            return driverResolver.driver(file.getSpec().getPolicy()).flatMap(driver -> {
                if (!driver.capabilities().contains(StorageCapability.PRESIGNED_SOURCE)) {
                    return Mono.empty();
                }
                return driver.source(file.getSpec().getStorageKey(), options)
                        .filter(source -> !source.proxyRequired() && source.url() != null);
            });
        });
    }

    // 缓存存储直链，确保内容接口重定向目标在刷新间保持稳定。
    private Mono<Void> cacheSourceUrl(String key, StorageSource source) {
        if (source.url() == null || source.expiresAt() == null) {
            return Mono.empty();
        }
        var ttl = cacheTtl(source.expiresAt());

        if (ttl.isZero() || ttl.isNegative()) {
            return Mono.empty();
        }

        var value = source.url() + "\u0000" + source.expiresAt() + "\u0000"
                + source.proxyRequired();
        return cacheStore
                .put(key, value, ttl)
                .onErrorResume(error -> Mono.empty());
    }

    // 解析缓存的存储直链，过期或损坏时视为未命中。
    private static StorageSource parseSourceUrl(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        var first = value.indexOf('\u0000');
        var second = value.indexOf('\u0000', first + 1);
        if (first <= 0 || second <= first + 1 || second == value.length() - 1) {
            return null;
        }
        try {
            var expiresAt = Instant.parse(value.substring(first + 1, second));
            if (!expiresAt.isAfter(Instant.now().plus(CACHE_SAFETY))) {
                return null;
            }
            return new StorageSource(
                    URI.create(value.substring(0, first)),
                    expiresAt,
                    Boolean.parseBoolean(value.substring(second + 1)));
        } catch (RuntimeException error) {
            return null;
        }
    }

    // 将有效期剩余时间减去安全余量作为缓存时长。
    private static Duration cacheTtl(Instant expiresAt) {
        var remaining = Duration.between(Instant.now(), expiresAt).minus(CACHE_SAFETY);
        return remaining.isZero() || remaining.isNegative() ? Duration.ZERO : remaining;
    }

    // 缓存键包含文件、选项和 TTL，避免不同用途互相污染。
    private static String sourceCacheKey(String fileId, StorageSourceOptions options) {
        var displayName = options.displayName() == null ? "" : options.displayName();
        return SOURCE_CACHE_PREFIX
                + fileId
                + ":"
                + options.ttl().toSeconds()
                + ":"
                + options.download()
                + ":"
                + Digests.sha256Hex(displayName);
    }

    // 直链不可用时回退到带令牌的公网代理地址，供供应商拉取素材。
    public Mono<StorageSource> providerSourceUrl(String fileId, StorageSourceOptions options) {
        return fileRecords.get(fileId).flatMap(file -> providerSourceForFile(fileId, options)
                .doOnError(error -> logProviderSourceFailure(
                        file,
                        "source-generation-failed",
                        error.getClass().getSimpleName()))
                .switchIfEmpty(Mono.defer(() -> {
                    logProviderSourceFailure(file, "source-generation-empty", null);
                    return Mono.empty();
                })));
    }

    // 供应商地址失败日志只保留定位字段，不输出直链、令牌或完整站点地址。
    private static void logProviderSourceFailure(
            StorageFile file, String reason, String errorType) {
        var spec = file.getSpec();
        log.warn(
                "供应商素材地址生成失败：file={} policy={} presigned=false errorType={} reason={}",
                file.getMetadata().getName(),
                spec.getPolicy(),
                errorType,
                reason);
    }

    // 预签名直链不可用时回退到站点代理地址。
    private Mono<StorageSource> providerSourceForFile(String fileId, StorageSourceOptions options) {
        return sourceUrl(fileId, options)
                .switchIfEmpty(Mono.defer(() -> downloadUrl(fileId, options.ttl())
                        .flatMap(download -> publicDownloadUrl(download.url())
                                .map(url -> new StorageSource(
                                        URI.create(url), download.expiresAt(), true)))));
    }

    // 将相对下载地址拼接为站点绝对地址并校验公网可达。
    private Mono<String> publicDownloadUrl(String path) {
        return parameterGroups
                .getSite()
                .flatMap(site -> Mono.fromCallable(() -> absolutePublicUrl(site.getSiteUrl(), path))
                        .subscribeOn(Schedulers.boundedElastic())
                        .doOnError(
                                IllegalArgumentException.class,
                                error -> log.warn(
                                        "供应商素材站点地址无效：scheme={} host={} reason=site-url-invalid",
                                        siteScheme(site.getSiteUrl()),
                                        siteHost(site.getSiteUrl()))))
                .onErrorResume(IllegalArgumentException.class, error -> Mono.empty())
                .switchIfEmpty(Mono.defer(() -> {
                    log.warn("供应商素材站点地址不可用：scheme={} host={} reason=site-url-missing",
                            "missing", "missing");
                    return Mono.empty();
                }));
    }

    // 日志只输出站点协议和主机，避免暴露路径、查询参数或令牌。
    private static String siteScheme(String siteUrl) {
        try {
            return URI.create(siteUrl == null ? "" : siteUrl.trim()).getScheme();
        } catch (RuntimeException error) {
            return null;
        }
    }

    // 站点主机缺失时返回空值，由日志字段明确标记。
    private static String siteHost(String siteUrl) {
        try {
            return URI.create(siteUrl == null ? "" : siteUrl.trim()).getHost();
        } catch (RuntimeException error) {
            return null;
        }
    }

    // 保留站点路径前缀后追加接口路径，避免反向代理下丢失前缀。
    private String absolutePublicUrl(String siteUrl, String path) {
        if (!StringUtils.hasText(siteUrl)) {
            return null;
        }
        var base = URI.create(siteUrl.trim());
        var authority = base.getRawAuthority();
        if (base.getScheme() == null || authority == null) {
            return null;
        }
        var basePath = base.getRawPath() == null ? "" : base.getRawPath().replaceAll("/+$", "");
        var candidate = base.getScheme() + "://" + authority + basePath
                + (path.startsWith("/") ? path : "/" + path);
        outboundRequestValidator.validate(candidate, "供应商素材地址");
        return candidate;
    }

    // 校验下载令牌与目标文件是否匹配。
    public void verify(String token, String fileId) {
        transferTokens.verifyDownload(token, fileId);
    }

    // 非可读状态统一按文件不存在处理。
    private void ensureActive(StorageFile file) {
        if (file.getSpec().getState() != StorageFileState.ACTIVE) {
            throw new ApiException(HttpStatus.NOT_FOUND, "storage-file-not-found", "文件不存在。");
        }
    }
}
