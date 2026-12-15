package cn.tolim.pudans.core.ai.catalog;

import cn.tolim.pudans.contract.ai.CatalogEntry;
import cn.tolim.pudans.contract.ai.CatalogKind;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryCreateRequest;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryUpdateRequest;
import cn.tolim.pudans.core.ai.AiSupport;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.ai.catalog.CatalogEntryRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class CatalogEntries {

    private static final Pattern KEY_PATTERN =
            Pattern.compile("^[a-z0-9][a-z0-9._-]{0,127}$");

    private final CatalogEntryRepository entries;

    private Clock clock = Clock.systemUTC();

    public Flux<CatalogEntry> list(String catalogKind) {
        return StringUtils.hasText(catalogKind)
                ? entries.findAllByKind(kind(catalogKind))
                : entries.findAll();
    }

    public Mono<CatalogEntry> get(UUID id) {
        return entries
                .findById(id)
                .switchIfEmpty(Mono.error(new ApiException(
                        HttpStatus.NOT_FOUND,
                        "catalog-entry-not-found",
                        "目录项不存在。")));
    }

    public Mono<CatalogEntry> find(UUID id) {
        return entries.findById(id);
    }

    public Mono<CatalogEntry> create(CatalogEntryCreateRequest request) {
        if (request == null) {
            return Mono.error(bodyRequired());
        }
        return Mono.defer(() -> {
            var now = Instant.now(clock);
            var catalogKind = kind(request.catalogKind());
            var entryKey = key(request.entryKey());
            var parentKey = optionalKey(request.parentKey());
            var validFrom = request.validFrom();
            var validTo = request.validTo();
            validateWindow(validFrom, validTo);
            return validateParent(catalogKind, entryKey, parentKey)
                    .then(Mono.defer(() -> entries.insert(new CatalogEntry(
                            UUID.randomUUID(),
                            catalogKind,
                            entryKey,
                            AiSupport.requiredText(
                                    request.label(),
                                    "catalog-entry-label-required",
                                    "目录项显示名称不能为空。"),
                            request.description(),
                            parentKey,
                            request.sortOrder() == null
                                    ? 100
                                    : AiSupport.nonNegative(
                                            request.sortOrder(),
                                            "catalog-entry-sort-invalid",
                                            "目录项排序不能为负数。"),
                            request.enabled() == null || request.enabled(),
                            request.metadata() == null ? Map.of() : Map.copyOf(request.metadata()),
                            validFrom,
                            validTo,
                            now,
                            now))));
        });
    }

    public Mono<CatalogEntry> update(UUID id, CatalogEntryUpdateRequest request) {
        if (request == null) {
            return Mono.error(bodyRequired());
        }
        return Mono.defer(() -> get(id).flatMap(existing -> {
            var now = Instant.now(clock);
            var catalogKind = request.catalogKind() == null
                    ? existing.catalogKind()
                    : kind(request.catalogKind());
            if (!existing.catalogKind().equals(catalogKind)) {
                return Mono.error(kindImmutable());
            }
            var entryKey = request.entryKey() == null
                    ? existing.entryKey()
                    : key(request.entryKey());
            if (!existing.entryKey().equals(entryKey)) {
                return Mono.error(keyImmutable());
            }
            var validFrom = request.validFrom() == null
                    ? existing.validFrom()
                    : request.validFrom();
            var validTo = request.validTo() == null
                    ? existing.validTo()
                    : request.validTo();
            validateWindow(validFrom, validTo);
            var parentKey = request.parentKey() == null
                    ? existing.parentKey()
                    : optionalKey(request.parentKey());
            var enabled = request.enabled() == null ? existing.enabled() : request.enabled();
            var updated = new CatalogEntry(
                    existing.id(),
                    catalogKind,
                    entryKey,
                    StringUtils.hasText(request.label())
                            ? request.label().trim()
                            : existing.label(),
                    request.description() == null
                            ? existing.description()
                            : request.description(),
                    parentKey,
                    request.sortOrder() == null
                            ? existing.sortOrder()
                            : AiSupport.nonNegative(
                                    request.sortOrder(),
                                    "catalog-entry-sort-invalid",
                                    "目录项排序不能为负数。"),
                    enabled,
                    request.metadata() == null
                            ? existing.metadata()
                            : Map.copyOf(request.metadata()),
                    validFrom,
                    validTo,
                    existing.createdAt(),
                    now);
            var parentChanged =
                    request.parentKey() != null && !Objects.equals(parentKey, existing.parentKey());
            var parentValidation = parentChanged
                    ? validateParent(catalogKind, entryKey, parentKey)
                    : Mono.<Void>empty();
            return parentValidation.then(Mono.defer(() -> existing.enabled() && !enabled
                    ? validateDisable(existing, now).then(Mono.defer(() -> entries.update(updated)))
                    : entries.update(updated)));
        }));
    }

    public Mono<CatalogEntry> disable(UUID id) {
        return get(id).flatMap(this::disable);
    }

    public Mono<CatalogEntry> disable(CatalogEntry entry) {
        return Mono.defer(() -> {
            if (!entry.enabled()) {
                return Mono.just(entry);
            }
            var now = Instant.now(clock);
            return validateDisable(entry, now)
                    .then(Mono.defer(() -> entries.update(disabled(entry, now))));
        });
    }

    public Mono<Void> delete(UUID id) {
        return disable(id).then();
    }

    private Mono<Void> validateDisable(CatalogEntry entry, Instant now) {
        var referenceCheck = CatalogKind.EXPLORE_CATEGORY.code().equals(entry.catalogKind())
                ? entries.isReferenced(entry.catalogKind(), entry.entryKey())
                : Mono.just(false);
        return referenceCheck
                .flatMap(referenced -> Boolean.TRUE.equals(referenced)
                        ? Mono.<Void>error(inUse())
                        : Mono.<Void>empty())
                .then(Mono.defer(() -> isUsable(entry, now)
                        ? entries
                                .findActiveByKind(entry.catalogKind(), now)
                                .filter(other -> !other.id().equals(entry.id()))
                                .hasElements()
                                .flatMap(hasOther -> hasOther
                                        ? Mono.<Void>empty()
                                        : Mono.<Void>error(lastUsable()))
                        : Mono.<Void>empty()));
    }

    private Mono<Void> validateParent(String catalogKind, String entryKey, String parentKey) {
        if (parentKey == null) {
            return Mono.empty();
        }
        if (parentKey.equals(entryKey)) {
            return Mono.error(parentInvalid());
        }
        return entries
                .existsByKindAndKey(catalogKind, parentKey)
                .flatMap(exists -> Boolean.TRUE.equals(exists)
                        ? Mono.<Void>empty()
                        : Mono.<Void>error(parentInvalid()));
    }

    private static boolean isUsable(CatalogEntry entry, Instant at) {
        return entry.enabled()
                && (entry.validFrom() == null || !entry.validFrom().isAfter(at))
                && (entry.validTo() == null || entry.validTo().isAfter(at));
    }

    private static CatalogEntry disabled(CatalogEntry entry, Instant updatedAt) {
        return new CatalogEntry(
                entry.id(),
                entry.catalogKind(),
                entry.entryKey(),
                entry.label(),
                entry.description(),
                entry.parentKey(),
                entry.sortOrder(),
                false,
                entry.metadata(),
                entry.validFrom(),
                entry.validTo(),
                entry.createdAt(),
                updatedAt);
    }

    private static String kind(String value) {
        var normalized = AiSupport.requiredText(
                        value,
                        "catalog-entry-kind-invalid",
                        "目录类型不能为空。")
                .toLowerCase(Locale.ROOT);
        if (CatalogKind.fromCode(normalized).isEmpty()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "catalog-entry-kind-invalid",
                    "不支持的目录类型。");
        }
        return normalized;
    }

    private static String key(String value) {
        var normalized = AiSupport.requiredText(
                value, "catalog-entry-key-invalid", "目录键不能为空。");
        if (!KEY_PATTERN.matcher(normalized).matches()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "catalog-entry-key-invalid",
                    "目录键只能包含小写字母、数字、点、下划线和连字符。");
        }
        return normalized;
    }

    private static String optionalKey(String value) {
        return StringUtils.hasText(value) ? key(value) : null;
    }

    private static void validateWindow(Instant validFrom, Instant validTo) {
        if (validFrom != null && validTo != null && !validTo.isAfter(validFrom)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "catalog-entry-validity-invalid",
                    "目录项失效时间必须晚于生效时间。");
        }
    }

    private static ApiException bodyRequired() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "catalog-entry-body-required",
                "请求体不能为空。");
    }

    private static ApiException kindImmutable() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "catalog-entry-kind-immutable",
                "目录类型不能修改。");
    }

    private static ApiException keyImmutable() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "catalog-entry-key-immutable",
                "目录键不能修改。");
    }

    private static ApiException parentInvalid() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "catalog-entry-parent-invalid",
                "父目录项不存在、不属于同一目录类型或引用自身。");
    }

    private static ApiException inUse() {
        return new ApiException(
                HttpStatus.CONFLICT,
                "catalog-entry-in-use",
                "目录项已被模板、活动或作品引用，无法停用。");
    }

    private static ApiException lastUsable() {
        return new ApiException(
                HttpStatus.CONFLICT,
                "catalog-entry-last-active",
                "目录类型至少需要保留一个可用项，无法停用。");
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }
}
