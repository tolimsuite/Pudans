package cn.tolim.pudans.core.creation.endpoint;

import static org.springdoc.core.fn.builders.apiresponse.Builder.responseBuilder;
import static org.springdoc.core.fn.builders.content.Builder.contentBuilder;
import static org.springdoc.core.fn.builders.requestbody.Builder.requestBodyBuilder;
import static org.springdoc.core.fn.builders.schema.Builder.schemaBuilder;

import cn.tolim.pudans.contract.ai.CatalogEntry;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryCreateRequest;
import cn.tolim.pudans.contract.ai.dto.CatalogEntryUpdateRequest;
import cn.tolim.pudans.core.creation.content.ContentCategories;
import cn.tolim.pudans.extension.contract.endpoint.CustomEndpoint;
import cn.tolim.pudans.infra.exception.ApiException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springdoc.webflux.core.fn.SpringdocRouteBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;

@Component
@RequiredArgsConstructor
public class ContentCategoryEndpoint implements CustomEndpoint {

    private static final String TAG = "CreationContentV1alpha1";

    private final ContentCategories categories;

    private final CreationAudit audits;

    // 分类管理只暴露探索分类的增删改查。
    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return SpringdocRouteBuilder.route()
                .GET("/contentcategories", this::list, builder -> builder
                        .operationId("listContentCategories")
                        .description("List all explore content categories, including disabled ones.")
                        .tag(TAG)
                        .response(responseBuilder().implementationArray(CatalogEntry.class)))
                .POST("/contentcategories", this::create, builder -> builder
                        .operationId("createContentCategory")
                        .description("Create an explore content category.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder()
                                                .implementation(CatalogEntryCreateRequest.class))))
                        .response(responseBuilder().implementation(CatalogEntry.class)))
                .PATCH("/contentcategories/{name}", this::update, builder -> builder
                        .operationId("updateContentCategory")
                        .description("Update an explore content category without changing its key.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder()
                                                .implementation(CatalogEntryUpdateRequest.class))))
                        .response(responseBuilder().implementation(CatalogEntry.class)))
                .DELETE("/contentcategories/{name}", this::disable, builder -> builder
                        .operationId("deleteContentCategory")
                        .description("Disable an explore content category while keeping existing references.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("204").description("Category disabled")))
                .build();
    }

    // 列表包含已停用分类，供恢复与审计。
    private Mono<ServerResponse> list(ServerRequest request) {
        return ServerResponse.ok().body(categories.list(), CatalogEntry.class);
    }

    // 创建后写审计并返回 201。
    private Mono<ServerResponse> create(ServerRequest request) {
        return request
                .bodyToMono(CatalogEntryCreateRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(categories::create)
                .flatMap(entry -> audits
                        .record(request, "CREATE_CATEGORY", "ContentCategory", entry.id().toString(), snapshot(entry))
                        .thenReturn(entry))
                .flatMap(entry -> ServerResponse.status(HttpStatus.CREATED).bodyValue(entry));
    }

    // 分类键不可变，改键请求会被服务层拒绝。
    private Mono<ServerResponse> update(ServerRequest request) {
        var categoryId = uuidPath(request);
        return request
                .bodyToMono(CatalogEntryUpdateRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> categories.update(categoryId, body))
                .flatMap(entry -> audits
                        .record(request, "UPDATE_CATEGORY", "ContentCategory", entry.id().toString(), snapshot(entry))
                        .thenReturn(entry))
                .flatMap(entry -> ServerResponse.ok().bodyValue(entry));
    }

    // 删除语义为停用，保留既有引用。
    private Mono<ServerResponse> disable(ServerRequest request) {
        var categoryId = uuidPath(request);
        return categories
                .disable(categoryId)
                .flatMap(entry -> audits
                        .record(request, "DISABLE_CATEGORY", "ContentCategory", entry.id().toString(), snapshot(entry))
                        .thenReturn(entry))
                .then(ServerResponse.noContent().build());
    }

    // 审计快照保留分类键与启用状态。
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

    // 路径参数非法时按分类不存在处理。
    private static UUID uuidPath(ServerRequest request) {
        try {
            return UUID.fromString(request.pathVariable("name"));
        } catch (IllegalArgumentException error) {
            throw new ApiException(HttpStatus.NOT_FOUND, "content-category-not-found", "分类不存在。");
        }
    }
}
