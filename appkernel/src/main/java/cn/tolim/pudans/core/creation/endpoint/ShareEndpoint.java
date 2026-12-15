package cn.tolim.pudans.core.creation.endpoint;

import static org.springdoc.core.fn.builders.apiresponse.Builder.responseBuilder;
import static org.springdoc.core.fn.builders.content.Builder.contentBuilder;
import static org.springdoc.core.fn.builders.requestbody.Builder.requestBodyBuilder;
import static org.springdoc.core.fn.builders.schema.Builder.schemaBuilder;

import cn.tolim.pudans.contract.creation.dto.PublicShareView;
import cn.tolim.pudans.contract.creation.dto.ShareCreateRequest;
import cn.tolim.pudans.contract.creation.dto.ShareCreation;
import cn.tolim.pudans.contract.storage.StorageFile;
import cn.tolim.pudans.core.creation.content.Shares;
import cn.tolim.pudans.extension.contract.endpoint.CustomEndpoint;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.utils.ReactiveRequestIdentity;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springdoc.webflux.core.fn.SpringdocRouteBuilder;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;

@Component
@RequiredArgsConstructor
public class ShareEndpoint implements CustomEndpoint {

    private static final String TAG = "ShareV1alpha1";

    private static final String CACHE_CONTROL = "private, max-age=300";

    private final Shares shares;

    private final ReactiveRequestIdentity identity;

    private final CreationAudit audits;

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return SpringdocRouteBuilder.route()
                .POST("/shares", this::createShare, builder -> builder
                        .operationId("createShare")
                        .description("Create an expiring private share for an owned work, generation result or conversation session.")
                        .tag(TAG)
                        .requestBody(requestBodyBuilder()
                                .required(true)
                                .content(contentBuilder()
                                        .mediaType(MediaType.APPLICATION_JSON_VALUE)
                                        .schema(schemaBuilder().implementation(ShareCreateRequest.class))))
                        .response(responseBuilder()
                                .responseCode("201")
                                .description("Created share")
                                .implementation(ShareCreation.class)))
                .GET("/shares/-/mine", this::listOwnedShares, builder -> builder
                        .operationId("listOwnedShares")
                        .description("List shares created by the current identity.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").description("Owned shares")))
                .DELETE("/shares/{name}", this::revokeShare, builder -> builder
                        .operationId("revokeShare")
                        .description("Revoke a share owned by the current identity.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("204").description("Share revoked")))
                .GET("/publicshares/{token}", this::publicShare, builder -> builder
                        .operationId("getPublicShare")
                        .description("Read a private share anonymously by token.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").implementation(PublicShareView.class)))
                .GET("/publicshares/{token}/media", this::publicMedia, builder -> builder
                        .operationId("getPublicShareMedia")
                        .description("Stream media for a private share anonymously by token.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").description("Share media")))
                .HEAD("/publicshares/{token}/media", this::publicMediaHead, builder -> builder
                        .operationId("headPublicShareMedia")
                        .description("Read media headers for a private share anonymously by token.")
                        .tag(TAG)
                        .response(responseBuilder().responseCode("200").description("Share media headers")))
                .build();
    }

    private Mono<ServerResponse> createShare(ServerRequest request) {
        return identity.resolve(request).flatMap(owner -> request
                .bodyToMono(ShareCreateRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空。")))
                .flatMap(body -> shares.create(owner, body).flatMap(created -> audits
                        .record(request, "CREATE_SHARE", "Share", created.id().toString(), createSnapshot(body, created))
                        .thenReturn(created))))
                .flatMap(created -> ServerResponse.status(HttpStatus.CREATED).bodyValue(created));
    }

    private Mono<ServerResponse> listOwnedShares(ServerRequest request) {
        return identity.resolve(request)
                .flatMap(shares::listOwned)
                .flatMap(items -> ServerResponse.ok().bodyValue(items));
    }

    private Mono<ServerResponse> revokeShare(ServerRequest request) {
        return identity.resolve(request)
                .flatMap(owner -> {
                    var shareId = uuidPath(request);
                    return shares
                            .revoke(owner, shareId)
                            .then(audits.record(
                                    request,
                                    "REVOKE_SHARE",
                                    "Share",
                                    shareId.toString(),
                                    Map.of("shareId", shareId.toString())))
                            .then(ServerResponse.noContent().build());
                });
    }

    private Mono<ServerResponse> publicShare(ServerRequest request) {
        return shares
                .publicView(request.pathVariable("token"), clientIp(request))
                .flatMap(view -> ServerResponse.ok()
                        .header(HttpHeaders.CACHE_CONTROL, "no-store")
                        .bodyValue(view));
    }

    private Mono<ServerResponse> publicMedia(ServerRequest request) {
        return shares
                .publicMedia(request.pathVariable("token"), clientIp(request))
                .flatMap(media -> shares
                        .recordAccess(media.shareId())
                        .onErrorResume(error -> Mono.empty())
                        .thenReturn(media))
                .flatMap(media -> ServerResponse.ok()
                        .headers(headers -> mediaHeaders(headers, media.file(), media.result().contentLength()))
                        .body(BodyInserters.fromDataBuffers(media.result().body())));
    }

    private Mono<ServerResponse> publicMediaHead(ServerRequest request) {
        return shares
                .publicMediaMetadata(request.pathVariable("token"), clientIp(request))
                .flatMap(media -> ServerResponse.ok()
                        .headers(headers -> mediaHeaders(headers, media.file(), media.file().getSpec().getSize()))
                        .build());
    }

    private static void mediaHeaders(HttpHeaders headers, StorageFile file, long contentLength) {
        headers.setContentType(contentType(file.getSpec().getContentType()));
        headers.setContentLength(contentLength);
        headers.setContentDisposition(ContentDisposition.inline()
                .filename(fileName(file), StandardCharsets.UTF_8)
                .build());
        headers.set(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL);
    }

    private static String fileName(StorageFile file) {
        var originalName = file.getSpec().getOriginalName();
        return StringUtils.hasText(originalName) ? originalName : file.getMetadata().getName();
    }

    private static MediaType contentType(String value) {
        if (!StringUtils.hasText(value)) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
        try {
            return MediaType.parseMediaType(value);
        } catch (IllegalArgumentException error) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    private static UUID uuidPath(ServerRequest request) {
        try {
            return UUID.fromString(request.pathVariable("name"));
        } catch (RuntimeException error) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND, "share-not-found", "分享链接不可用。");
        }
    }

    private static String clientIp(ServerRequest request) {
        var forwarded = request.headers().firstHeader("X-Forwarded-For");
        if (StringUtils.hasText(forwarded)) {
            var first = forwarded.split(",", 2)[0].trim();
            if (StringUtils.hasText(first)) {
                return first;
            }
        }
        return request.remoteAddress()
                .map(InetSocketAddress::getAddress)
                .filter(Objects::nonNull)
                .map(address -> address.getHostAddress())
                .orElse("unknown");
    }

    private static Map<String, Object> createSnapshot(
            ShareCreateRequest request, ShareCreation created) {
        var snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("shareId", created.id().toString());
        snapshot.put("resourceType", request.resourceType());
        snapshot.put("resourceId", request.resourceId() == null ? null : request.resourceId().toString());
        snapshot.put("expiresAt", created.expiresAt());
        return snapshot;
    }
}
