package cn.tolim.pudans.core.ai.endpoint;

import static org.springdoc.core.fn.builders.apiresponse.Builder.responseBuilder;
import static org.springdoc.core.fn.builders.content.Builder.contentBuilder;
import static org.springdoc.core.fn.builders.requestbody.Builder.requestBodyBuilder;
import static org.springdoc.core.fn.builders.schema.Builder.schemaBuilder;

import cn.tolim.pudans.contract.ai.CatalogEntry;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryCreateRequest;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryUpdateRequest;
import cn.tolim.pudans.core.ai.catalog.CatalogEntries;
import cn.tolim.pudans.core.audit.AuditLog;
import cn.tolim.pudans.extension.contract.endpoint.CustomEndpoint;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springdoc.webflux.core.fn.SpringdocRouteBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;

@Slf4j
@Component
@RequiredArgsConstructor
public class AiCatalogEntryEndpoint implements CustomEndpoint {

    private static final String TAG = "CatalogEntryV1alpha1";

    private final CatalogEntries entries;

    private final AuditLog auditLog;

    // 注册可运营目录项管理路由。
    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return SpringdocRouteBuilder.route()
                .GET("/catalogentries", this::list, builder -> builder.operationId("listCatalogEntries")
                        .description("List catalog entries, optionally filtered by catalog kind.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").implementationArray(CatalogEntry.class)))
                .POST("/catalogentries", this::create, builder -> builder.operationId("createCatalogEntry")
                        .description("Create a catalog entry.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder()
                                                .implementation(CatalogEntryCreateRequest.class))))
                        .response(responseBuilder().implementation(CatalogEntry.class)))
                .GET("/catalogentries/{name}", this::get, builder -> builder.operationId("getCatalogEntry")
                        .description("Get a catalog entry.")
                        .tag(TAG)
                        .response(responseBuilder().implementation(CatalogEntry.class)))
                .PATCH("/catalogentries/{name}", this::update, builder -> builder.operationId("updateCatalogEntry")
                        .description("Update a catalog entry.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder()
                                                .implementation(CatalogEntryUpdateRequest.class))))
                        .response(responseBuilder().implementation(CatalogEntry.class)))
                .DELETE("/catalogentries/{name}", this::delete, builder -> builder.operationId("deleteCatalogEntry")
                        .description("Disable a catalog entry while keeping historical references.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("204").description("Catalog entry disabled")))
                .build();
    }

    private Mono<ServerResponse> list(ServerRequest request) {
        return ServerResponse.ok().body(
                entries.list(request.queryParam("kind").orElse(null)), CatalogEntry.class);
    }

    private Mono<ServerResponse> create(ServerRequest request) {
        return request.bodyToMono(CatalogEntryCreateRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(entries::create)
                .flatMap(entry -> audit(
                                request,
                                "CREATE_CATALOG_ENTRY",
                                entry.id().toString(),
                                snapshot(entry))
                        .thenReturn(entry))
                .flatMap(entry -> ServerResponse.status(HttpStatus.CREATED).bodyValue(entry));
    }

    private Mono<ServerResponse> get(ServerRequest request) {
        return entries.get(id(request)).flatMap(entry -> ServerResponse.ok().bodyValue(entry));
    }

    private Mono<ServerResponse> update(ServerRequest request) {
        var id = id(request);
        return request.bodyToMono(CatalogEntryUpdateRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> entries.update(id, body))
                .flatMap(entry -> audit(
                                request,
                                "UPDATE_CATALOG_ENTRY",
                                entry.id().toString(),
                                snapshot(entry))
                        .thenReturn(entry))
                .flatMap(entry -> ServerResponse.ok().bodyValue(entry));
    }

    private Mono<ServerResponse> delete(ServerRequest request) {
        var id = id(request);
        return entries
                .disable(id)
                .flatMap(entry -> audit(
                                request,
                                "DISABLE_CATALOG_ENTRY",
                                entry.id().toString(),
                                snapshot(entry))
                        .thenReturn(entry))
                .then(ServerResponse.noContent().build());
    }

    private Mono<Void> audit(
            ServerRequest request,
            String operation,
            String resourceName,
            Map<String, Object> snapshot) {
        return auditLog
                .recordChild(
                        request.exchange(),
                        null,
                        operation,
                        "CatalogEntry",
                        resourceName,
                        "SUCCESS",
                        snapshot,
                        null)
                .onErrorResume(error -> {
                    log.warn("记录目录项审计失败：{}", error.getMessage());
                    return Mono.empty();
                });
    }

    private static Map<String, Object> snapshot(CatalogEntry entry) {
        var snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("catalogKind", entry.catalogKind());
        snapshot.put("entryKey", entry.entryKey());
        if (entry.sortOrder() != null) {
            snapshot.put("sortOrder", entry.sortOrder());
        }
        snapshot.put("enabled", entry.enabled());
        if (entry.parentKey() != null) {
            snapshot.put("parentKey", entry.parentKey());
        }
        return Map.copyOf(snapshot);
    }

    private static java.util.UUID id(ServerRequest request) {
        return AiEndpointSupport.uuid(
                request.pathVariable("name"),
                "catalog-entry-id-invalid",
                "目录项标识不是有效 UUID。");
    }
}
