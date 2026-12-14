package cn.tolim.pudans.core.creation.archive;

import cn.tolim.pudans.contract.creation.Asset;
import cn.tolim.pudans.contract.creation.CreationValues;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.dto.AssetFacetBucket;
import cn.tolim.pudans.contract.creation.dto.AssetFacets;
import cn.tolim.pudans.contract.creation.dto.AssetPage;
import cn.tolim.pudans.contract.creation.dto.AssetRegisterRequest;
import cn.tolim.pudans.contract.creation.dto.AssetReuseDraft;
import cn.tolim.pudans.contract.creation.dto.AssetUpdateRequest;
import cn.tolim.pudans.contract.creation.dto.AssetView;
import cn.tolim.pudans.contract.storage.StorageFile;
import cn.tolim.pudans.contract.storage.StorageFileState;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.r2dbc.creation.CreationCursor;
import cn.tolim.pudans.infra.r2dbc.creation.GenerationTaskStore;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class Assets {

    private static final int MAX_ANCESTORS = 32;

    private static final int NAME_MAX_LENGTH = 512;

    private static final String EMPTY_STATE = "暂无资产。";

    private static final String SOURCE_CREATION = "creation";

    private final AssetRepository assets;

    private final GenerationTaskStore generationTasks;

    private final StorageTransfer storageTransfer;

    private Clock clock = Clock.systemUTC();

    public Mono<AssetPage> items(
            RequestIdentity identity,
            String kind,
            String source,
            String q,
            String cursor,
            Integer requestedLimit) {
        var limit = CreationCursor.limit(requestedLimit);
        var position = CreationCursor.decode(cursor, "asset-cursor-invalid");
        return assets
                .list(identity, kind, source, q, position, limit + 1)
                .map(fetched -> page(fetched, limit));
    }

    public Mono<AssetPage> allItems(
            String kind,
            String source,
            String q,
            String cursor,
            Integer requestedLimit) {
        var limit = CreationCursor.limit(requestedLimit);
        var position = CreationCursor.decode(cursor, "asset-cursor-invalid");
        return assets
                .listAll(kind, source, q, position, limit + 1)
                .map(fetched -> page(fetched, limit));
    }

    public Mono<AssetFacets> facets(RequestIdentity identity) {
        return facets(assets.kindFacets(identity), assets.sourceFacets(identity), assets.count(identity));
    }

    public Mono<AssetFacets> allFacets() {
        return facets(assets.kindFacetsAll(), assets.sourceFacetsAll(), assets.countAll());
    }

    private Mono<AssetFacets> facets(
            Mono<List<AssetFacetBucket>> kinds,
            Mono<List<AssetFacetBucket>> sources,
            Mono<Long> count) {
        return Mono.zip(kinds, sources, count)
                .map(tuple -> {
                    var total = tuple.getT3();
                    var empty = total == 0;
                    return new AssetFacets(
                            total,
                            empty ? List.of() : tuple.getT1(),
                            empty ? List.of() : tuple.getT2(),
                            empty ? EMPTY_STATE : null,
                            now());
                });
    }

    public Mono<AssetView> view(RequestIdentity identity, UUID assetId) {
        return require(identity, assetId)
                .flatMap(asset -> ancestors(identity, asset).map(parents -> new AssetView(asset, parents)));
    }

    // 重命名只更新显示名称，不触碰文件与其他元数据。
    public Mono<Asset> rename(RequestIdentity identity, UUID assetId, AssetUpdateRequest request) {
        if (request == null || !StringUtils.hasText(request.name())) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "asset-name-required", "资产名称不能为空。"));
        }
        var name = request.name().trim();
        if (name.length() > NAME_MAX_LENGTH) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "asset-name-too-long", "资产名称不能超过 512 个字符。"));
        }
        return assets
                .renameOwned(assetId, identity, name, now())
                .switchIfEmpty(Mono.error(notFound()));
    }

    // 软删除立即从详情、列表和统计中隐藏。
    public Mono<Void> delete(RequestIdentity identity, UUID assetId) {
        return assets
                .findOwned(assetId, identity)
                .switchIfEmpty(Mono.error(notFound()))
                .flatMap(asset -> assets
                        .isReferenced(asset.id())
                        .flatMap(referenced -> referenced
                                ? Mono.error(new ApiException(
                                        HttpStatus.CONFLICT,
                                        "asset-in-use",
                                        "资产已被作品、模板或活动引用，无法删除。"))
                                : assets.softDeleteOwned(asset.id(), identity, now())
                                        .flatMap(deleted -> deleted ? Mono.empty() : Mono.error(notFound()))));
    }

    public Mono<AssetReuseDraft> reuse(RequestIdentity identity, UUID assetId) {
        return require(identity, assetId).map(asset -> new AssetReuseDraft(
                asset.id(),
                asset.id(),
                asset.storageFileId(),
                asset.generationTaskId(),
                asset.kind(),
                asset.source(),
                asset.prompt(),
                asset.settings(),
                asset.tags(),
                asset.metadata(),
                now()));
    }

    // 外部登记要求关联文件已就绪且生成任务成功，防止提前挂空资产。
    public Mono<Asset> register(AssetRegisterRequest request, RequestIdentity identity) {
        return register(request, identity, false);
    }

    // 归档链路在任务完成前登记结果资产，仅允许同包内部调用。
    Mono<Asset> registerArchived(AssetRegisterRequest request, RequestIdentity identity) {
        return register(request, identity, true);
    }

    // 外部登记与归档登记共用校验，仅在任务状态门槛上不同。
    private Mono<Asset> register(
            AssetRegisterRequest request, RequestIdentity identity, boolean archived) {
        if (request == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "asset-register-body-required", "资产登记内容不能为空。"));
        }
        if (!StringUtils.hasText(request.storageFileId())) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "asset-storage-file-required", "资产必须关联已创建的文件。"));
        }
        if (!StringUtils.hasText(request.kind()) || !StringUtils.hasText(request.source())) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "asset-type-required", "资产类型和来源不能为空。"));
        }
        if (!CreationValues.ASSET_KINDS.contains(request.kind().trim())
                || !CreationValues.ASSET_SOURCES.contains(request.source().trim())) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST, "asset-type-invalid", "资产类型或来源无效。"));
        }
        var storageFileId = request.storageFileId().trim();
        var kind = request.kind().trim();
        var source = request.source().trim();
        if (request.generationTaskId() != null && !SOURCE_CREATION.equals(source)) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "asset-generation-task-source-invalid",
                    "关联生成记录时资产来源必须为创作。"));
        }
        if (archived && request.generationTaskId() == null) {
            return Mono.error(new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "asset-archived-task-required",
                    "归档结果资产必须关联生成记录。"));
        }
        var task = request.generationTaskId() == null
                ? Mono.<GenerationTask>empty()
                : validateGenerationTask(request.generationTaskId(), identity)
                        .flatMap(found -> archived ? Mono.just(found) : requireSucceeded(found));
        return task
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(found -> loadFile(storageFileId, identity)
                        .flatMap(file -> {
                            var contentType = validateContentType(kind, file);
                            if (found.isPresent() && !archived) {
                                return requireTaskResult(
                                                found.get(),
                                                storageFileId,
                                                identity,
                                                kind,
                                                source)
                                        .flatMap(existing -> validateParent(
                                                        request.parentAssetId(), identity)
                                                .thenReturn(existing));
                            }
                            return validateParent(request.parentAssetId(), identity)
                                    .then(findOrInsert(
                                            request,
                                            storageFileId,
                                            file,
                                            contentType,
                                            identity));
                        }))
                .onErrorMap(
                        DataIntegrityViolationException.class,
                        error -> new ApiException(
                                HttpStatus.BAD_REQUEST,
                                "asset-reference-invalid",
                                "资产引用的生成记录或父资产无效。",
                                error));
    }

    public Mono<Asset> require(RequestIdentity identity, UUID assetId) {
        return assets
                .findOwned(assetId, identity)
                .switchIfEmpty(Mono.error(notFound()));
    }

    // 管理端封面选择只校验资产存在，权限由调用端的管理接口负责。
    public Mono<Asset> requireAny(UUID assetId) {
        return assets
                .findById(assetId)
                .switchIfEmpty(Mono.error(notFound()));
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "asset-not-found", "资产不存在。");
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    private Mono<StorageFile> validateFile(StorageFile file, RequestIdentity identity) {
        var spec = file.getSpec();
        if (spec == null
                || !StringUtils.hasText(spec.getOwner())
                || !spec.getOwner().equals(identity.ownerId())) {
            return Mono.error(new ApiException(
                    HttpStatus.NOT_FOUND, "asset-storage-file-not-found", "关联文件不存在。"));
        }
        if (spec.getState() != StorageFileState.ACTIVE) {
            return Mono.error(new ApiException(
                    HttpStatus.CONFLICT, "asset-storage-file-not-ready", "关联文件尚未就绪。"));
        }
        return Mono.just(file);
    }

    // 生成记录必须同属当前工作区，跨区引用按不存在处理。
    private Mono<GenerationTask> validateGenerationTask(UUID generationTaskId, RequestIdentity identity) {
        return generationTasks
                .findById(generationTaskId)
                .filter(task -> Objects.equals(task.ownerId(), identity.ownerId())
                        && Objects.equals(task.workspaceId(), identity.workspaceId()))
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND,
                        "asset-generation-task-not-found",
                        "生成记录不存在。")));
    }

    // 外部登记只能引用成功任务，防止提前挂空结果资产。
    private static Mono<GenerationTask> requireSucceeded(GenerationTask task) {
        if (task.status() != GenerationTask.Status.SUCCEEDED) {
            return Mono.error(new ApiException(
                    HttpStatus.CONFLICT,
                    "asset-generation-task-not-succeeded",
                    "只有成功完成的生成记录可以登记结果资产。"));
        }
        return Mono.just(task);
    }

    // 文件缺失统一收敛为 404，避免暴露他人文件是否存在。
    private Mono<StorageFile> loadFile(String storageFileId, RequestIdentity identity) {
        return storageTransfer
                .getFile(storageFileId)
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND, "asset-storage-file-not-found", "关联文件不存在。")))
                .flatMap(file -> validateFile(file, identity));
    }

    // 幂等登记必须命中任务结果清单，防止伪造任务与文件的关联。
    private Mono<Asset> requireTaskResult(
            GenerationTask task,
            String storageFileId,
            RequestIdentity identity,
            String kind,
            String source) {
        return assets
                .findByStorageFile(storageFileId, task.id(), identity)
                .switchIfEmpty(Mono.error(generationResultInvalid()))
                .filter(existing -> kind.equals(existing.kind()) && source.equals(existing.source()))
                .switchIfEmpty(Mono.error(generationResultInvalid()))
                .filter(existing -> task.resultAssetIds().stream()
                        .map(Assets::parseUuid)
                        .anyMatch(existing.id()::equals))
                .switchIfEmpty(Mono.error(generationResultInvalid()));
    }

    // 同一文件与任务组合只保留一条资产，重复登记直接复用。
    private Mono<Asset> findOrInsert(
            AssetRegisterRequest request,
            String storageFileId,
            StorageFile file,
            String contentType,
            RequestIdentity identity) {
        return assets
                .findByStorageFile(storageFileId, request.generationTaskId(), identity)
                .switchIfEmpty(Mono.defer(
                        () -> insert(request, storageFileId, file, contentType, identity)));
    }

    private Mono<Void> validateParent(UUID parentAssetId, RequestIdentity identity) {
        if (parentAssetId == null) {
            return Mono.empty();
        }
        return require(identity, parentAssetId)
                .onErrorMap(
                        ApiException.class,
                        error -> new ApiException(
                                HttpStatus.NOT_FOUND, "asset-parent-not-found", "父资产不存在。"))
                .then();
    }

    // 文件元数据作为兜底名称与尺寸，保证未填字段可用。
    private Mono<Asset> insert(
            AssetRegisterRequest request,
            String storageFileId,
            StorageFile file,
            String contentType,
            RequestIdentity identity) {
        var now = now();
        var spec = file.getSpec();
        var asset = new Asset(
                UUID.randomUUID(),
                identity.ownerId(),
                identity.workspaceId(),
                request.kind().trim(),
                request.source().trim(),
                storageFileId,
                request.generationTaskId(),
                request.parentAssetId(),
                StringUtils.hasText(request.name()) ? request.name().trim() : spec.getOriginalName(),
                request.description(),
                request.prompt(),
                request.settings() == null ? Map.of() : request.settings(),
                contentType,
                spec.getSize(),
                request.width(),
                request.height(),
                request.durationMs(),
                request.tags() == null ? List.of() : request.tags(),
                request.metadata() == null ? Map.of() : request.metadata(),
                CreationValues.ASSET_STATUS_ACTIVE,
                now,
                now);
        return assets.insert(asset);
    }

    // 媒体类资产必须与文件内容类型一致，非媒体类型不得占用媒体编码。
    private static String validateContentType(String kind, StorageFile file) {
        var contentType = normalizedContentType(file.getSpec().getContentType());
        var mediaType = GenerationTask.MediaType.fromContentType(contentType);
        if ("image".equals(kind) || "video".equals(kind) || "audio".equals(kind)) {
            if (mediaType.isEmpty() || !kind.equals(mediaType.get().getCode())) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "asset-kind-content-type-mismatch",
                        "资产类型与文件内容类型不一致。");
            }
            return contentType;
        }
        if (mediaType.isPresent()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "asset-kind-content-type-mismatch",
                    "资产类型与文件内容类型不一致。");
        }
        return contentType;
    }

    // 去掉参数并转小写，非法值返回 null 交由上层判定。
    private static String normalizedContentType(String contentType) {
        if (!StringUtils.hasText(contentType)) {
            return null;
        }
        var separator = contentType.indexOf(';');
        var value = (separator < 0 ? contentType : contentType.substring(0, separator))
                .trim()
                .toLowerCase(Locale.ROOT);
        return value.contains("/") ? value : null;
    }

    // 各类不匹配共用同一错误码，避免暴露内部校验分支。
    private static ApiException generationResultInvalid() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "asset-generation-result-invalid",
                "所选文件不是该生成记录的成功结果。");
    }

    // 历史数据可能不是合法 UUID，解析失败按缺失处理。
    private static UUID parseUuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException | NullPointerException error) {
            return null;
        }
    }

    private Mono<List<Asset>> ancestors(RequestIdentity identity, Asset asset) {
        var seen = new HashSet<UUID>();
        seen.add(asset.id());
        var result = new ArrayList<Asset>();
        return loadAncestor(identity, asset.parentAssetId(), seen, result, 0)
                .then(Mono.fromSupplier(() -> List.copyOf(result)));
    }

    private Mono<Void> loadAncestor(
            RequestIdentity identity,
            UUID parentId,
            Set<UUID> seen,
            List<Asset> result,
            int depth) {
        if (parentId == null || depth >= MAX_ANCESTORS || !seen.add(parentId)) {
            return Mono.empty();
        }
        return assets
                .findOwned(parentId, identity)
                .flatMap(parent -> {
                    result.add(parent);
                    return loadAncestor(identity, parent.parentAssetId(), seen, result, depth + 1);
                })
                .then();
    }

    private AssetPage page(List<Asset> fetched, int limit) {
        var hasMore = fetched.size() > limit;
        var items = hasMore ? fetched.subList(0, limit) : fetched;
        var nextCursor = hasMore && !items.isEmpty()
                ? CreationCursor.encode(items.getLast().updatedAt(), items.getLast().id())
                : null;
        return new AssetPage(
                List.copyOf(items),
                nextCursor,
                limit,
                items.isEmpty() ? EMPTY_STATE : null,
                now());
    }

    private Instant now() {
        return clock.instant();
    }
}
