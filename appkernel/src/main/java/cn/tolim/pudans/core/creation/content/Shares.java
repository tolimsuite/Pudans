package cn.tolim.pudans.core.creation.content;

import cn.tolim.pudans.contract.agent.dto.AgentSessionShareMessage;
import cn.tolim.pudans.contract.creation.Asset;
import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.Share;
import cn.tolim.pudans.contract.creation.Work;
import cn.tolim.pudans.contract.creation.dto.PublicShareMedia;
import cn.tolim.pudans.contract.creation.dto.PublicShareView;
import cn.tolim.pudans.contract.creation.dto.ShareCreateRequest;
import cn.tolim.pudans.contract.creation.dto.ShareCreation;
import cn.tolim.pudans.contract.creation.dto.ShareView;
import cn.tolim.pudans.contract.storage.StorageFile;
import cn.tolim.pudans.contract.storage.StorageFileState;
import cn.tolim.pudans.contract.user.User;
import cn.tolim.pudans.core.creation.provider.GenerationModelCatalog;
import cn.tolim.pudans.core.creation.provider.GenerationModelProfile;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.core.storage.driver.StorageReadOptions;
import cn.tolim.pudans.core.storage.driver.StorageReadResult;
import cn.tolim.pudans.core.user.Accounts;
import cn.tolim.pudans.extension.contract.ApiGroups;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentSessionEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentSessionRepository;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.r2dbc.creation.GenerationTaskStore;
import cn.tolim.pudans.infra.r2dbc.creation.ShareRepository;
import cn.tolim.pudans.infra.r2dbc.creation.WorkRepository;
import cn.tolim.pudans.infra.utils.Digests;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class Shares {

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final Set<String> RESOURCE_TYPES = Set.of("work", "generation", "agent-session");

    private static final List<String> PUBLIC_PARAMETER_KEYS =
            List.of("ratio", "resolution", "duration", "size", "quantity", "background", "previewMode");

    private static final int DEFAULT_TTL_HOURS = 168;

    private static final int MIN_TTL_HOURS = 1;

    private static final int MAX_TTL_HOURS = 720;

    private static final int SUMMARY_MAX_LENGTH = 160;

    private static final int TITLE_MAX_LENGTH = 80;

    private static final int MAX_SHARED_MESSAGES = 500;

    private static final String TOKEN_URL_PREFIX = "/s/";

    private final ShareRepository shares;

    private final WorkRepository works;

    private final AssetRepository assets;

    private final GenerationTaskStore tasks;

    private final AgentSessionRepository agentSessions;

    private final AgentMessageRepository agentMessages;

    private final StorageTransfer storageTransfer;

    private final GenerationModelCatalog models;

    private final Accounts accounts;

    private final PublicShareLimits limits;

    private Clock clock = Clock.systemUTC();

    public Mono<ShareCreation> create(RequestIdentity identity, ShareCreateRequest request) {
        return Mono.defer(() -> {
            if (request == null) {
                return Mono.error(new ApiException(
                        HttpStatus.BAD_REQUEST, "share-body-required", "分享内容不能为空。"));
            }
            var resourceType = normalizeResourceType(request.resourceType());
            var ttlHours = normalizeTtl(request.ttlHours());
            if (request.resourceId() == null) {
                return Mono.error(new ApiException(
                        HttpStatus.BAD_REQUEST, "share-resource-required", "必须选择要分享的资源。"));
            }
            return validateResource(resourceType, request.resourceId(), identity.ownerId(), identity.workspaceId())
                    .then(Mono.defer(() -> {
                        var token = newToken();
                        var now = now();
                        var share = new Share(
                                UUID.randomUUID(),
                                Digests.sha256Hex(token),
                                resourceType,
                                request.resourceId(),
                                identity.ownerId(),
                                identity.workspaceId(),
                                now,
                                now.plus(Duration.ofHours(ttlHours)),
                                null,
                                null,
                                0);
                        return shares.insert(share)
                                .map(created -> new ShareCreation(
                                        created.id(), token, TOKEN_URL_PREFIX + token, created.expiresAt()));
                    }));
        });
    }

    public Mono<List<ShareView>> listOwned(RequestIdentity identity) {
        return shares
                .listOwned(identity.ownerId(), identity.workspaceId())
                .flatMapMany(Flux::fromIterable)
                .concatMap(this::view)
                .collectList();
    }

    public Mono<Void> revoke(RequestIdentity identity, UUID shareId) {
        return shares.findById(shareId).flatMap(share -> {
            if (!owns(share.ownerId(), share.workspaceId(), identity.ownerId(), identity.workspaceId())) {
                return Mono.error(shareNotFound());
            }
            if (share.revokedAt() != null) {
                return Mono.empty();
            }
            return shares.revoke(
                    share.id(), identity.ownerId(), identity.workspaceId(), now()).then();
        });
    }

    public Mono<PublicShareView> publicView(String token, String clientIp) {
        return resolvePublic(token, clientIp).flatMap(this::publicView);
    }

    public Mono<PublicMedia> publicMedia(String token, String clientIp) {
        return resolvePublic(token, clientIp).flatMap(resolved -> {
            var file = resolved.resource().file();
            if (file == null) {
                return Mono.error(shareNotFound());
            }
            return storageTransfer
                    .open(file.getMetadata().getName(), StorageReadOptions.full())
                    .map(result -> new PublicMedia(resolved.share().id(), file, result));
        });
    }

    public Mono<PublicMediaMetadata> publicMediaMetadata(String token, String clientIp) {
        return resolvePublic(token, clientIp).flatMap(resolved -> {
            var file = resolved.resource().file();
            return file == null
                    ? Mono.error(shareNotFound())
                    : Mono.just(new PublicMediaMetadata(resolved.share().id(), file));
        });
    }

    public Mono<Void> recordAccess(UUID shareId) {
        return shares.recordAccess(shareId, now()).then();
    }

    private Mono<ResolvedShare> resolvePublic(String token, String clientIp) {
        if (!StringUtils.hasText(token)) {
            return Mono.error(shareNotFound());
        }
        var tokenHash = Digests.sha256Hex(token);
        return limits
                .check(tokenHash, clientIp)
                .then(shares.findByTokenHash(tokenHash))
                .switchIfEmpty(Mono.error(shareNotFound()))
                .flatMap(share -> {
                    if (share.revokedAt() != null) {
                        return Mono.error(shareNotFound());
                    }
                    if (!share.expiresAt().isAfter(now())) {
                        return Mono.error(shareExpired());
                    }
                    return resolveResource(
                                    share.resourceType(),
                                    share.resourceId(),
                                    share.ownerId(),
                                    share.workspaceId())
                            .map(resource -> new ResolvedShare(share, resource, token));
                });
    }

    private Mono<ShareView> view(Share share) {
        var revoked = share.revokedAt() != null;
        var expired = !share.expiresAt().isAfter(now());
        return resolveResource(
                        share.resourceType(),
                        share.resourceId(),
                        share.ownerId(),
                        share.workspaceId())
                .map(resource -> new ShareView(
                        share.id(),
                        share.resourceType(),
                        share.resourceId(),
                        title(resource),
                        summary(resource),
                        share.createdAt(),
                        share.expiresAt(),
                        revoked,
                        expired,
                        share.accessCount()))
                .onErrorResume(error -> Mono.just(new ShareView(
                        share.id(),
                        share.resourceType(),
                        share.resourceId(),
                        "资源不可用",
                        null,
                        share.createdAt(),
                        share.expiresAt(),
                        revoked,
                        expired,
                        share.accessCount())));
    }

    private Mono<PublicShareView> publicView(ResolvedShare resolved) {
        var resource = resolved.resource();
        var share = resolved.share();
        return authorName(share.ownerId())
                .defaultIfEmpty("")
                .flatMap(author -> {
                    if (resource.session() != null) {
                        return sharedMessages(resource.session())
                                .flatMap(messages -> recordAccess(share.id())
                                        .onErrorResume(error -> Mono.empty())
                                        .thenReturn(new PublicShareView(
                                                share.resourceType(),
                                                "session",
                                                title(resource),
                                                null,
                                                null,
                                                Map.of(),
                                                createdAt(resource),
                                                share.expiresAt(),
                                                StringUtils.hasText(author) ? author : null,
                                                null,
                                                messages)));
                    }
                    return modelName(resource)
                            .defaultIfEmpty("")
                            .map(modelName -> new PublicShareView(
                                    share.resourceType(),
                                    kind(resource),
                                    title(resource),
                                    prompt(resource),
                                    StringUtils.hasText(modelName) ? modelName : null,
                                    parameters(resource),
                                    createdAt(resource),
                                    share.expiresAt(),
                                    StringUtils.hasText(author) ? author : null,
                                    media(resource, resolved.token()),
                                    List.of()));
                });
    }

    // 只公开用户与助手的可见文本，过滤系统摘要、工具调用和附件数据。
    private Mono<List<AgentSessionShareMessage>> sharedMessages(AgentSessionEntity session) {
        return agentMessages
                .findBySessionIdOrderByCreatedAtDesc(session.getId(), PageRequest.of(0, MAX_SHARED_MESSAGES))
                .filter(message -> "user".equals(message.getRole()) || "assistant".equals(message.getRole()))
                .flatMap(message -> {
                    var text = sharedMessageText(message);
                    if (!StringUtils.hasText(text)) {
                        return Mono.empty();
                    }
                    return Mono.just(new AgentSessionShareMessage(
                            message.getId(),
                            message.getRole(),
                            text,
                            message.getCreatedAt() == null ? null : message.getCreatedAt().toInstant()));
                })
                .collectList()
                .map(items -> items.reversed());
    }

    private Mono<Void> validateResource(
            String resourceType, UUID resourceId, String ownerId, String workspaceId) {
        return resolveResource(resourceType, resourceId, ownerId, workspaceId).then();
    }

    private Mono<ResolvedResource> resolveResource(
            String resourceType, UUID resourceId, String ownerId, String workspaceId) {
        if ("work".equals(resourceType)) {
            return works
                    .findById(resourceId)
                    .filter(work -> owns(work.ownerId(), work.workspaceId(), ownerId, workspaceId))
                    .filter(work -> !CreationValues.CONTENT_STATUS_ARCHIVED.equals(work.status()))
                    .switchIfEmpty(Mono.error(resourceNotFound()))
                    .flatMap(work -> workAsset(work, ownerId, workspaceId)
                            .flatMap(asset -> storageFile(asset)
                                    .map(file -> new ResolvedResource(work, null, asset, file, null))));
        }
        if ("generation".equals(resourceType)) {
            return tasks
                    .findById(resourceId)
                    .filter(task -> owns(task.ownerId(), task.workspaceId(), ownerId, workspaceId))
                    .switchIfEmpty(Mono.error(resourceNotFound()))
                    .flatMap(task -> {
                        if (task.status() != GenerationTask.Status.SUCCEEDED) {
                            return Mono.error(notSucceeded());
                        }
                        return resultAsset(task, ownerId, workspaceId)
                                .flatMap(asset -> storageFile(asset)
                                        .map(file -> new ResolvedResource(null, task, asset, file, null)));
                    });
        }
        if ("agent-session".equals(resourceType)) {
            return agentSessions
                    .findByIdAndOwnerIdAndWorkspaceId(resourceId, ownerId, workspaceId)
                    .switchIfEmpty(Mono.error(resourceNotFound()))
                    .map(session -> new ResolvedResource(null, null, null, null, session));
        }
        return Mono.error(new ApiException(
                HttpStatus.BAD_REQUEST, "share-resource-type-invalid", "分享资源类型无效。"));
    }

    private Mono<Asset> workAsset(Work work, String ownerId, String workspaceId) {
        if (work.primaryAssetId() == null) {
            return Mono.error(resourceNotFound());
        }
        return assets
                .findById(work.primaryAssetId())
                .filter(asset -> owns(asset.ownerId(), asset.workspaceId(), ownerId, workspaceId))
                .filter(asset -> CreationValues.ASSET_STATUS_ACTIVE.equals(asset.status()))
                .switchIfEmpty(Mono.error(resourceNotFound()));
    }

    private Mono<Asset> resultAsset(GenerationTask task, String ownerId, String workspaceId) {
        return Flux.fromIterable(task.resultAssetIds())
                .flatMap(assetId -> parseUuid(assetId).map(Mono::just).orElseGet(Mono::empty))
                .concatMap(assets::findById)
                .filter(asset -> owns(asset.ownerId(), asset.workspaceId(), ownerId, workspaceId))
                .filter(asset -> CreationValues.ASSET_STATUS_ACTIVE.equals(asset.status()))
                .next()
                .switchIfEmpty(Mono.error(resourceNotFound()));
    }

    private static PublicShareMedia media(ResolvedResource resource, String token) {
        var file = resource.file();
        return new PublicShareMedia(
                ApiGroups.API_PREFIX + "/publicshares/" + token + "/media",
                contentType(file, resource.asset()),
                size(file, resource.asset()),
                resource.asset().width(),
                resource.asset().height(),
                resource.asset().durationMs());
    }

    private Mono<StorageFile> storageFile(Asset asset) {
        if (!StringUtils.hasText(asset.storageFileId())) {
            return Mono.error(resourceNotFound());
        }
        return storageTransfer
                .getFile(asset.storageFileId())
                .filter(file -> file.getSpec() != null)
                .filter(file -> file.getSpec().getState() == StorageFileState.ACTIVE)
                .filter(file -> !StringUtils.hasText(file.getSpec().getOwner())
                        || file.getSpec().getOwner().equals(asset.ownerId()))
                .switchIfEmpty(Mono.error(resourceNotFound()));
    }

    private Mono<String> authorName(String ownerId) {
        return accounts
                .getUser(ownerId)
                .map(Shares::displayName)
                .filter(StringUtils::hasText)
                .onErrorResume(error -> Mono.empty());
    }

    private Mono<String> modelName(ResolvedResource resource) {
        var metadata = resource.work() == null ? null : resource.work().metadata();
        var modelId = resource.task() != null
                ? resource.task().modelId()
                : metadata == null ? null : metadataUuid(metadata.get("modelId"));
        if (modelId == null) {
            return Mono.empty();
        }
        return models
                .resolve(modelId)
                .map(GenerationModelProfile::displayName)
                .filter(StringUtils::hasText)
                .onErrorResume(error -> Mono.empty());
    }

    private static String kind(ResolvedResource resource) {
        if (resource.session() != null) {
            return "session";
        }
        if (resource.asset() != null && StringUtils.hasText(resource.asset().kind())) {
            return resource.asset().kind().trim().toLowerCase(Locale.ROOT);
        }
        return resource.task() == null ? null : resource.task().mediaType().getCode();
    }

    private static String title(ResolvedResource resource) {
        if (resource.session() != null) {
            return StringUtils.hasText(resource.session().getTitle())
                    ? resource.session().getTitle().trim()
                    : "未命名会话";
        }
        if (resource.work() != null && StringUtils.hasText(resource.work().title())) {
            return resource.work().title().trim();
        }
        if (resource.asset() != null && StringUtils.hasText(resource.asset().name())) {
            return resource.asset().name().trim();
        }
        var prompt = prompt(resource);
        return prompt == null ? "生成结果" : firstSentence(prompt);
    }

    private static String summary(ResolvedResource resource) {
        if (resource.session() != null) {
            return null;
        }
        if (resource.work() != null && StringUtils.hasText(resource.work().description())) {
            return truncate(resource.work().description().trim(), SUMMARY_MAX_LENGTH);
        }
        var prompt = prompt(resource);
        return prompt == null ? null : truncate(prompt, SUMMARY_MAX_LENGTH);
    }

    private static String prompt(ResolvedResource resource) {
        if (resource.session() != null) {
            return null;
        }
        if (resource.task() != null && StringUtils.hasText(resource.task().prompt())) {
            return resource.task().prompt().trim();
        }
        return resource.asset() != null && StringUtils.hasText(resource.asset().prompt())
                ? resource.asset().prompt().trim()
                : null;
    }

    private static Map<String, Object> parameters(ResolvedResource resource) {
        var settings = resource.task() != null && !resource.task().settings().isEmpty()
                ? resource.task().settings()
                : resource.asset() == null ? null : resource.asset().settings();
        var result = new LinkedHashMap<String, Object>();
        if (settings == null) {
            return result;
        }
        for (var key : PUBLIC_PARAMETER_KEYS) {
            var value = settings.get(key);
            if (value != null) {
                result.put(key, value);
            }
        }
        return result;
    }

    // 分享只提取可见文本块，忽略思考、搜索、工具调用与附件数据。
    private static String sharedMessageText(AgentMessageEntity message) {
        var content = message.toContract().content();
        if (content == null || content.isEmpty()) {
            return null;
        }
        var direct = sharedTextValue(content.get("text"));
        if (StringUtils.hasText(direct)) {
            return direct.trim();
        }
        var single = sharedTextValue(content.get("content"));
        if (StringUtils.hasText(single)) {
            return single.trim();
        }
        if (!(content.get("blocks") instanceof List<?> blocks)) {
            return null;
        }
        var text = new StringBuilder();
        for (var item : blocks) {
            if (!(item instanceof Map<?, ?> block)) {
                continue;
            }
            var type = sharedTextValue(block.get("type"));
            if (!"text".equals(type) && !"markdown".equals(type)) {
                continue;
            }
            var value = sharedTextValue(block.get("text"));
            if (!StringUtils.hasText(value)) {
                value = sharedTextValue(block.get("content"));
            }
            if (!StringUtils.hasText(value)) {
                continue;
            }
            if (!text.isEmpty()) {
                text.append("\n\n");
            }
            text.append(value.trim());
        }
        return text.isEmpty() ? null : text.toString();
    }

    private static String sharedTextValue(Object value) {
        return value instanceof String text ? text : null;
    }

    private static Instant createdAt(ResolvedResource resource) {
        if (resource.session() != null) {
            return resource.session().getCreatedAt() == null
                    ? null
                    : resource.session().getCreatedAt().toInstant();
        }
        return resource.work() != null ? resource.work().createdAt() : resource.task().createdAt();
    }

    private static String contentType(StorageFile file, Asset asset) {
        if (StringUtils.hasText(file.getSpec().getContentType())) {
            return file.getSpec().getContentType().trim();
        }
        return StringUtils.hasText(asset.contentType())
                ? asset.contentType().trim()
                : "application/octet-stream";
    }

    private static Long size(StorageFile file, Asset asset) {
        return file.getSpec().getSize() > 0 ? file.getSpec().getSize() : asset.size();
    }

    private static String displayName(User user) {
        var spec = user.getSpec();
        return spec == null ? null : spec.getDisplayName();
    }

    private static UUID metadataUuid(Object value) {
        if (value instanceof UUID uuid) {
            return uuid;
        }
        if (value instanceof String text && StringUtils.hasText(text)) {
            return parseUuid(text).orElse(null);
        }
        return null;
    }

    private static Optional<UUID> parseUuid(String value) {
        try {
            return Optional.of(UUID.fromString(value));
        } catch (RuntimeException error) {
            return Optional.empty();
        }
    }

    private static String normalizeResourceType(String value) {
        if (!StringUtils.hasText(value)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "share-resource-type-invalid", "分享资源类型无效。");
        }
        var normalized = value.trim().toLowerCase(Locale.ROOT);
        if (!RESOURCE_TYPES.contains(normalized)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "share-resource-type-invalid", "分享资源类型无效。");
        }
        return normalized;
    }

    private static int normalizeTtl(Integer ttlHours) {
        var value = ttlHours == null ? DEFAULT_TTL_HOURS : ttlHours;
        if (value < MIN_TTL_HOURS || value > MAX_TTL_HOURS) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "share-ttl-invalid", "分享有效期必须在 1 到 720 小时之间。");
        }
        return value;
    }

    private static boolean owns(String ownerId, String workspaceId, String expectedOwner, String expectedWorkspace) {
        return expectedOwner.equals(ownerId) && expectedWorkspace.equals(workspaceId);
    }

    private static String newToken() {
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String firstSentence(String value) {
        var sentence = value.split("[。！？!?；;\\n]", 2)[0].trim();
        return truncate(StringUtils.hasText(sentence) ? sentence : value, TITLE_MAX_LENGTH);
    }

    private static String truncate(String value, int length) {
        return value.length() <= length ? value : value.substring(0, length);
    }

    private static ApiException resourceNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "share-resource-not-found", "分享资源不存在或无权访问。");
    }

    private static ApiException notSucceeded() {
        return new ApiException(
                HttpStatus.BAD_REQUEST, "share-generation-not-succeeded", "只有生成成功的任务可以分享。");
    }

    private static ApiException shareNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "share-not-found", "分享链接不可用。");
    }

    private static ApiException shareExpired() {
        return new ApiException(HttpStatus.GONE, "share-expired", "分享链接已过期");
    }

    private Instant now() {
        return Instant.now(clock);
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    public record PublicMedia(UUID shareId, StorageFile file, StorageReadResult result) {}

    public record PublicMediaMetadata(UUID shareId, StorageFile file) {}

    private record ResolvedResource(
            Work work,
            GenerationTask task,
            Asset asset,
            StorageFile file,
            AgentSessionEntity session) {}

    private record ResolvedShare(Share share, ResolvedResource resource, String token) {}
}
