package cn.tolim.pudans.core.creation.content;

import cn.tolim.pudans.contract.ai.CatalogEntry;
import cn.tolim.pudans.contract.ai.CatalogKind;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryCreateRequest;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryUpdateRequest;
import cn.tolim.pudans.core.ai.catalog.AiCatalogs;
import cn.tolim.pudans.core.ai.catalog.CatalogEntries;
import cn.tolim.pudans.infra.exception.ApiException;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class ContentCategories {

    private static final int MAX_CATEGORY_KEY_LENGTH = 128;

    private static final String CATALOG_KIND = CatalogKind.EXPLORE_CATEGORY.code();

    private final AiCatalogs catalogs;

    private final CatalogEntries entries;

    // 管理列表包含已停用分类，便于恢复与审计
    public Flux<CatalogEntry> list() {
        return entries.list(CATALOG_KIND);
    }

    // 仅允许创建探索分类，目录类型由服务端固定
    public Mono<CatalogEntry> create(CatalogEntryCreateRequest request) {
        if (request == null) {
            return Mono.error(bodyRequired());
        }
        if (!isExploreKind(request.catalogKind())) {
            return Mono.error(kindInvalid());
        }
        return entries.create(new CatalogEntryCreateRequest(
                CATALOG_KIND,
                request.entryKey(),
                request.label(),
                request.description(),
                request.parentKey(),
                request.sortOrder(),
                request.enabled(),
                request.metadata(),
                request.validFrom(),
                request.validTo()));
    }

    // 分类键保持不变，避免既有内容失去引用
    public Mono<CatalogEntry> update(UUID id, CatalogEntryUpdateRequest request) {
        if (request == null) {
            return Mono.error(bodyRequired());
        }
        if (!isExploreKind(request.catalogKind())) {
            return Mono.error(kindInvalid());
        }
        return requireExplore(id).flatMap(existing -> {
            if (StringUtils.hasText(request.entryKey())
                    && !existing.entryKey().equals(request.entryKey().trim())) {
                return Mono.error(new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "content-category-key-immutable",
                        "分类键不能修改。"));
            }
            return entries.update(existing.id(), new CatalogEntryUpdateRequest(
                    CATALOG_KIND,
                    existing.entryKey(),
                    request.label(),
                    request.description(),
                    request.parentKey(),
                    request.sortOrder(),
                    request.enabled(),
                    request.metadata(),
                    request.validFrom(),
                    request.validTo()));
        });
    }

    // 删除只停用分类，不物理删除，引用与最后可用项保护由目录服务统一执行。
    public Mono<CatalogEntry> disable(UUID id) {
        return requireExplore(id).flatMap(existing -> entries.disable(existing));
    }

    // 作品提交前校验分类键是否仍然有效
    public Mono<Void> validate(String requestedCategoryKey) {
        var categoryKey = normalize(requestedCategoryKey);
        if (categoryKey == null) {
            return Mono.empty();
        }
        if (categoryKey.length() > MAX_CATEGORY_KEY_LENGTH) {
            return Mono.error(invalid());
        }
        return catalogs
                .explore()
                .flatMap(catalog -> catalog.categories().stream()
                                .anyMatch(category -> categoryKey.equals(category.key()))
                        ? Mono.empty()
                        : Mono.error(invalid()));
    }

    // 空白分类统一视为未选择
    public static String normalize(String categoryKey) {
        return StringUtils.hasText(categoryKey) ? categoryKey.trim() : null;
    }

    // 只接受探索分类，其他目录类型按不存在处理。
    private Mono<CatalogEntry> requireExplore(UUID id) {
        return entries
                .find(id)
                .filter(entry -> CATALOG_KIND.equals(entry.catalogKind()))
                .switchIfEmpty(Mono.error(notFound()));
    }

    // 未传类型时默认按探索分类处理，兼容旧调用方。
    private static boolean isExploreKind(String catalogKind) {
        return !StringUtils.hasText(catalogKind)
                || CATALOG_KIND.equals(catalogKind.trim().toLowerCase(Locale.ROOT));
    }

    // 分类无效与停用共用同一提示，避免暴露内部状态。
    private static ApiException invalid() {
        return new ApiException(
                HttpStatus.BAD_REQUEST, "content-category-invalid", "分类不存在或已停用。");
    }

    // 管理端读取缺失分类时返回 404。
    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "content-category-not-found", "分类不存在。");
    }

    // 请求体缺失统一 400，避免空指针进入业务分支。
    private static ApiException bodyRequired() {
        return new ApiException(
                HttpStatus.BAD_REQUEST, "content-category-body-required", "请求体不能为空。");
    }

    // 非探索分类一律拒绝，目录类型由服务端固定。
    private static ApiException kindInvalid() {
        return new ApiException(
                HttpStatus.BAD_REQUEST, "content-category-kind-invalid", "只能管理探索分类。");
    }
}
