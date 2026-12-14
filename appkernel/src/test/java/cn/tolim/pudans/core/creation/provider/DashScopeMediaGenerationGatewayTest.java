package cn.tolim.pudans.core.creation.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.creation.Asset;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.core.ai.gateway.AiChannelSecrets;
import cn.tolim.pudans.core.ai.provider.AiProviderHttp;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.core.storage.driver.StorageSource;
import cn.tolim.pudans.infra.r2dbc.ai.AiChannelEntity;
import cn.tolim.pudans.infra.r2dbc.ai.AiChannelRepository;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import com.alibaba.dashscope.common.Status;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class DashScopeMediaGenerationGatewayTest {

    private static final UUID CHANNEL_ID = UUID.randomUUID();

    private static final UUID MODEL_ID = UUID.randomUUID();

    private static final UUID OWNER_ID = UUID.randomUUID();

    private static final Map<String, String> CREDENTIALS = Map.of("apiKey", "secret");

    private static final int MAX_EDIT_INPUT_BYTES = 10 * 1024 * 1024;

    private static final int EDIT_INPUT_READ_LIMIT = MAX_EDIT_INPUT_BYTES + 1;

    @Mock
    DashScopeMediaClient client;

    @Mock
    AiChannelRepository channels;

    @Mock
    AiChannelSecrets secrets;

    @Mock
    AiProviderHttp http;

    @Mock
    AssetRepository assets;

    @Mock
    StorageTransfer storageTransfer;

    private DashScopeMediaGenerationGateway mediaGateway;

    private AiChannelEntity channel;

    @BeforeEach
    void setUp() {
        mediaGateway = new DashScopeMediaGenerationGateway(
                client, channels, secrets, assets, storageTransfer, http);
        channel = new AiChannelEntity();
        channel.setId(CHANNEL_ID);
        channel.setProvider("dashscope");
        channel.setStatus("active");
        channel.setBaseUrl("https://dashscope.aliyuncs.com/compatible-mode/v1");
    }

    @Test
    void reportsTheDashScopeProviderId() {
        assertThat(mediaGateway.provider()).isEqualTo("dashscope");
    }

    @Test
    void submitsTextToImageAndDownloadsTheProviderResult() {
        var bytes = "image-bytes".getBytes(StandardCharsets.UTF_8);
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.image(any())).thenReturn(Mono.just(new DashScopeMediaClient.ImageResult(
                "request-1", List.of(new DashScopeMediaClient.ImageContent(
                        "https://cdn.example/image.jpg", null)))));
        when(http.getBinaryStream(eq(URI.create("https://cdn.example/image.jpg")), any(Duration.class)))
                .thenReturn(Flux.just(buffer(bytes)));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.TEXT,
                        "qwen-image-3.0-pro",
                        Map.of("quantity", 2, "size", "1664x928"))))
                .assertNext(submission -> {
                    assertThat(submission.channelId()).isEqualTo(CHANNEL_ID);
                    assertThat(submission.state().phase()).isEqualTo(MediaGenerationGateway.Phase.SUCCEEDED);
                    assertThat(submission.state().providerTaskId()).isEqualTo("request-1");
                    var asset = submission.state().result().assets().getFirst();
                    assertThat(asset.providerAssetId()).isEqualTo("request-1-0");
                    assertThat(asset.originalName()).isEqualTo("image-1.jpg");
                    assertThat(asset.contentType()).isEqualTo("image/jpeg");
                    assertThat(readBytes(asset.body())).isEqualTo(bytes);
                })
                .verifyComplete();

        var image = ArgumentCaptor.forClass(DashScopeMediaClient.ImageRequest.class);
        verify(client).image(image.capture());
        assertThat(image.getValue().baseUrl()).isEqualTo("https://dashscope.aliyuncs.com/api/v1");
        assertThat(image.getValue().apiKey()).isEqualTo("secret");
        assertThat(image.getValue().model()).isEqualTo("qwen-image-3.0-pro");
        assertThat(image.getValue().size()).isEqualTo("1664*928");
        assertThat(image.getValue().quantity()).isEqualTo(2);
    }

    @Test
    void decodesBase64ImageContentWithoutDownloadingIt() {
        var bytes = "image-base64".getBytes(StandardCharsets.UTF_8);
        var dataUrl = "data:image/webp;base64," + Base64.getEncoder().encodeToString(bytes);
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.image(any())).thenReturn(Mono.just(new DashScopeMediaClient.ImageResult(
                "request-2", List.of(new DashScopeMediaClient.ImageContent(null, dataUrl)))));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.TEXT,
                        "qwen-image-3.0-pro",
                        Map.of("size", "1328x1328"))))
                .assertNext(submission -> {
                    var asset = submission.state().result().assets().getFirst();
                    assertThat(asset.originalName()).isEqualTo("image-1.webp");
                    assertThat(asset.contentType()).isEqualTo("image/webp");
                    assertThat(readBytes(asset.body())).isEqualTo(bytes);
                })
                .verifyComplete();

        verifyNoInteractions(http);
    }

    @Test
    void rejectsUnsupportedImageOperationBeforeCallingTheProvider() {
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.REFERENCE,
                        "qwen-image-3.0-pro",
                        Map.of("size", "1328*1328"))))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-operation-unsupported");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void submitsQwenImage3TextWithoutSizeForAutomaticResolution() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.image(any())).thenReturn(Mono.just(editResult()));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.TEXT,
                        "qwen-image-3.0-pro",
                        Map.of())))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.SUCCEEDED))
                .verifyComplete();

        var image = ArgumentCaptor.forClass(DashScopeMediaClient.ImageRequest.class);
        verify(client).image(image.capture());
        assertThat(image.getValue().size()).isNull();
        assertThat(image.getValue().quantity()).isEqualTo(1);
    }

    @Test
    void defaultsQwenImage2TextSizeToTheOfficialResolution() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.image(any())).thenReturn(Mono.just(editResult()));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.TEXT,
                        "qwen-image-2.0-pro",
                        Map.of())))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.SUCCEEDED))
                .verifyComplete();

        var image = ArgumentCaptor.forClass(DashScopeMediaClient.ImageRequest.class);
        verify(client).image(image.capture());
        assertThat(image.getValue().size()).isEqualTo("2048*2048");
    }

    @Test
    void normalizesImageSizeSeparatorsBeforeCallingTheProvider() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.image(any())).thenReturn(Mono.just(editResult()));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.TEXT,
                        "qwen-image-3.0-pro",
                        Map.of("size", "1024×1536"))))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.SUCCEEDED))
                .verifyComplete();

        var image = ArgumentCaptor.forClass(DashScopeMediaClient.ImageRequest.class);
        verify(client).image(image.capture());
        assertThat(image.getValue().size()).isEqualTo("1024*1536");
    }

    @Test
    void rejectsMalformedAndOutOfBoundsImageSizeBeforeCallingTheProvider() {
        for (var size : List.of("1024×", "256*1024", "2048*4096", "1024*1024*2")) {
            StepVerifier.create(mediaGateway.submit(request(
                            GenerationTask.MediaType.IMAGE,
                            GenerationTask.Operation.TEXT,
                            "qwen-image-3.0-pro",
                            Map.of("size", size))))
                    .expectErrorSatisfies(error -> {
                        var failure = failure(error);
                        assertThat(failure.code()).isEqualTo("generation-image-size-required");
                        assertThat(failure.requestSent()).isFalse();
                    })
                    .verify();
        }

        verifyNoInteractions(client);
    }

    @Test
    void rejectsOutOfRangeImageQuantityBeforeCallingTheProvider() {
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.TEXT,
                        "qwen-image-3.0-pro",
                        Map.of("size", "1328*1328", "quantity", 7))))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-quantity-invalid");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void submitsImageEditWithOneOwnedInputAndNoSize() {
        var asset = imageAsset("file-1", "image/png");
        var inputBytes = "first-image".getBytes(StandardCharsets.UTF_8);
        when(assets.findOwned(eq(asset.id()), any())).thenReturn(Mono.just(asset));
        when(storageTransfer.readBytes(eq(asset.storageFileId()), eq(EDIT_INPUT_READ_LIMIT)))
                .thenReturn(Mono.just(inputBytes));
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.image(any())).thenReturn(Mono.just(editResult()));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.EDIT,
                        "qwen-image-2.0-pro",
                        Map.of(),
                        List.of(asset.id().toString()))))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.SUCCEEDED))
                .verifyComplete();

        var image = ArgumentCaptor.forClass(DashScopeMediaClient.ImageRequest.class);
        verify(client).image(image.capture());
        assertThat(image.getValue().model()).isEqualTo("qwen-image-2.0-pro");
        assertThat(image.getValue().prompt()).isEqualTo("prompt");
        assertThat(image.getValue().size()).isNull();
        assertThat(image.getValue().quantity()).isEqualTo(1);
        assertThat(image.getValue().inputImages())
                .containsExactly("data:image/png;base64,"
                        + Base64.getEncoder().encodeToString(inputBytes));

        var identity = ArgumentCaptor.forClass(RequestIdentity.class);
        verify(assets).findOwned(eq(asset.id()), identity.capture());
        assertThat(identity.getValue().ownerId()).isEqualTo(OWNER_ID.toString());
        assertThat(identity.getValue().workspaceId()).isEqualTo("workspace-1");
        verifyNoInteractions(http);
    }

    @Test
    void submitsThreeImageEditInputsInOrderBeforeResolvingTheChannel() {
        var first = asset(" image ", "file-1", " IMAGE/PNG ");
        var second = imageAsset("file-2", "image/webp");
        var third = imageAsset("file-3", "image/gif");
        when(assets.findOwned(eq(first.id()), any())).thenReturn(Mono.just(first));
        when(assets.findOwned(eq(second.id()), any())).thenReturn(Mono.just(second));
        when(assets.findOwned(eq(third.id()), any())).thenReturn(Mono.just(third));
        when(storageTransfer.readBytes(anyString(), eq(EDIT_INPUT_READ_LIMIT)))
                .thenAnswer(invocation -> Mono.just(
                        ("bytes-" + invocation.getArgument(0, String.class))
                                .getBytes(StandardCharsets.UTF_8)));
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.image(any())).thenReturn(Mono.just(editResult()));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.EDIT,
                        "qwen-image-2.0-pro-2026-06-22",
                        Map.of("quantity", 3, "size", "1472x1140"),
                        List.of(
                                first.id().toString(),
                                second.id().toString(),
                                third.id().toString()))))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.SUCCEEDED))
                .verifyComplete();

        var image = ArgumentCaptor.forClass(DashScopeMediaClient.ImageRequest.class);
        verify(client).image(image.capture());
        assertThat(image.getValue().size()).isEqualTo("1472*1140");
        assertThat(image.getValue().quantity()).isEqualTo(3);
        assertThat(image.getValue().inputImages()).containsExactly(
                editDataUrl("image/png", "bytes-file-1"),
                editDataUrl("image/webp", "bytes-file-2"),
                editDataUrl("image/gif", "bytes-file-3"));

        var order = inOrder(assets, storageTransfer, channels);
        order.verify(assets).findOwned(eq(first.id()), any());
        order.verify(storageTransfer)
                .readBytes(eq(first.storageFileId()), eq(EDIT_INPUT_READ_LIMIT));
        order.verify(assets).findOwned(eq(second.id()), any());
        order.verify(storageTransfer)
                .readBytes(eq(second.storageFileId()), eq(EDIT_INPUT_READ_LIMIT));
        order.verify(assets).findOwned(eq(third.id()), any());
        order.verify(storageTransfer)
                .readBytes(eq(third.storageFileId()), eq(EDIT_INPUT_READ_LIMIT));
        order.verify(channels).findById(CHANNEL_ID);
    }

    @Test
    void rejectsImageEditReferenceCountsAndDuplicatesBeforeReadingAssets() {
        var first = UUID.randomUUID().toString();
        var second = UUID.randomUUID().toString();
        var third = UUID.randomUUID().toString();
        var fourth = UUID.randomUUID().toString();

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.EDIT,
                        "qwen-image-2.0-pro",
                        Map.of(),
                        List.of())))
                .expectErrorSatisfies(error -> assertThat(failure(error).code())
                        .isEqualTo("generation-reference-count-invalid"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.EDIT,
                        "qwen-image-2.0-pro",
                        Map.of(),
                        List.of(first, second, third, fourth))))
                .expectErrorSatisfies(error -> assertThat(failure(error).code())
                        .isEqualTo("generation-reference-count-invalid"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.EDIT,
                        "qwen-image-2.0-pro",
                        Map.of(),
                        List.of(first, first))))
                .expectErrorSatisfies(error -> assertThat(failure(error).code())
                        .isEqualTo("generation-reference-count-invalid"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.EDIT,
                        "qwen-image-2.0-pro",
                        Map.of(),
                        List.of("not-a-uuid"))))
                .expectErrorSatisfies(error -> assertThat(failure(error).code())
                        .isEqualTo("generation-input-asset-invalid"))
                .verify();

        verifyNoInteractions(assets, storageTransfer, channels, secrets, client);
    }

    @Test
    void rejectsUnverifiedImageEditModelsBeforeReadingAssets() {
        var input = UUID.randomUUID().toString();
        for (var model : List.of("qwen-image-3.0-pro", "qwen-image-edit-3.0-pro")) {
            StepVerifier.create(mediaGateway.submit(request(
                            GenerationTask.MediaType.IMAGE,
                            GenerationTask.Operation.EDIT,
                            model,
                            Map.of(),
                            List.of(input))))
                    .expectErrorSatisfies(error -> assertThat(failure(error).code())
                            .isEqualTo("generation-operation-unsupported"))
                    .verify();
        }

        verifyNoInteractions(assets, storageTransfer, channels, secrets, client);
    }

    @Test
    void rejectsNonImageAndIncompleteImageEditAssets() {
        var video = new Asset(
                UUID.randomUUID(),
                OWNER_ID.toString(),
                "workspace-1",
                "video",
                "upload",
                "file-video",
                null,
                null,
                "clip.mp4",
                null,
                null,
                Map.of(),
                "video/mp4",
                1L,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                "active",
                Instant.EPOCH,
                Instant.EPOCH);
        when(assets.findOwned(eq(video.id()), any())).thenReturn(Mono.just(video));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.EDIT,
                        "qwen-image-2.0-pro",
                        Map.of(),
                        List.of(video.id().toString()))))
                .expectErrorSatisfies(error -> assertThat(failure(error).code())
                        .isEqualTo("generation-input-asset-invalid"))
                .verify();

        var missingFile = imageAsset(null, "image/png");
        when(assets.findOwned(eq(missingFile.id()), any())).thenReturn(Mono.just(missingFile));
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.EDIT,
                        "qwen-image-2.0-pro",
                        Map.of(),
                        List.of(missingFile.id().toString()))))
                .expectErrorSatisfies(error -> assertThat(failure(error).code())
                        .isEqualTo("generation-input-asset-invalid"))
                .verify();

        var unsupportedType = imageAsset("file-svg", "image/svg+xml");
        when(assets.findOwned(eq(unsupportedType.id()), any()))
                .thenReturn(Mono.just(unsupportedType));
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.EDIT,
                        "qwen-image-2.0-pro",
                        Map.of(),
                        List.of(unsupportedType.id().toString()))))
                .expectErrorSatisfies(error -> assertThat(failure(error).code())
                        .isEqualTo("generation-input-asset-invalid"))
                .verify();

        verifyNoInteractions(storageTransfer, channels, secrets, client);
    }

    @Test
    void rejectsImageEditInputsLargerThanTenMegabytesBeforeResolvingTheChannel() {
        var oversized = imageAsset("file-large", "image/png");
        when(assets.findOwned(eq(oversized.id()), any())).thenReturn(Mono.just(oversized));
        when(storageTransfer.readBytes(eq(oversized.storageFileId()), eq(EDIT_INPUT_READ_LIMIT)))
                .thenReturn(Mono.just(new byte[MAX_EDIT_INPUT_BYTES + 1]));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.EDIT,
                        "qwen-image-2.0-pro",
                        Map.of(),
                        List.of(oversized.id().toString()))))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-input-asset-invalid");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(channels, secrets, client);
    }

    @Test
    void mapsEditDataBufferLimitErrorsToInvalidInputs() {
        var limited = imageAsset("file-limited", "image/jpeg");
        when(assets.findOwned(eq(limited.id()), any())).thenReturn(Mono.just(limited));
        when(storageTransfer.readBytes(eq(limited.storageFileId()), eq(EDIT_INPUT_READ_LIMIT)))
                .thenReturn(Mono.error(new DataBufferLimitException("limit")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.EDIT,
                        "qwen-image-2.0",
                        Map.of("quantity", 2),
                        List.of(limited.id().toString()))))
                .expectErrorSatisfies(error -> assertThat(failure(error).code())
                        .isEqualTo("generation-input-asset-invalid"))
                .verify();

        verifyNoInteractions(channels, secrets, client);
    }

    @Test
    void rejectsMissingOwnedImageEditAssetsBeforeResolvingTheChannel() {
        var missing = UUID.randomUUID();
        when(assets.findOwned(eq(missing), any())).thenReturn(Mono.empty());

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.EDIT,
                        "qwen-image-2.0-pro",
                        Map.of(),
                        List.of(missing.toString()))))
                .expectErrorSatisfies(error -> assertThat(failure(error).code())
                        .isEqualTo("generation-input-asset-not-found"))
                .verify();

        verifyNoInteractions(storageTransfer, channels, secrets, client);
    }

    @Test
    void rejectsTextInputsAndEditQuantitiesAboveSixBeforeReadingAssets() {
        var input = UUID.randomUUID().toString();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.TEXT,
                        "qwen-image-3.0-pro",
                        Map.of("size", "1328*1328"),
                        List.of(input))))
                .expectErrorSatisfies(error -> assertThat(failure(error).code())
                        .isEqualTo("generation-text-input-unsupported"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.EDIT,
                        "qwen-image-2.0-pro",
                        Map.of("quantity", 7),
                        List.of(input))))
                .expectErrorSatisfies(error -> assertThat(failure(error).code())
                        .isEqualTo("generation-quantity-invalid"))
                .verify();

        verifyNoInteractions(assets, storageTransfer, channels, secrets, client);
    }

    @Test
    void rejectsVideoReferenceWithoutAStorageFileBeforeCallingTheProvider() {
        var videoAsset = asset("video", null, "video/mp4");
        when(assets.findOwned(eq(videoAsset.id()), any())).thenReturn(Mono.just(videoAsset));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.REFERENCE,
                        "happywan-prime",
                        Map.of("resolution", "720P", "duration", 5),
                        List.of(videoAsset.id().toString()))))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code())
                            .isEqualTo(MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_CODE);
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(storageTransfer, client);
    }

    @Test
    void submitsVideoAndMapsTheProviderTaskState() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.submitVideo(any())).thenReturn(Mono.just(
                new DashScopeMediaClient.VideoSubmission("task-1", "request-1")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        "wan3.0-video",
                        Map.of("resolution", "720P", "duration", 5, "ratio", "自动", "audio", true))))
                .assertNext(submission -> {
                    assertThat(submission.providerTaskId()).isEqualTo("task-1");
                    assertThat(submission.providerRequestId()).isEqualTo("request-1");
                    assertThat(submission.state().phase()).isEqualTo(MediaGenerationGateway.Phase.PENDING);
                })
                .verifyComplete();

        var video = ArgumentCaptor.forClass(DashScopeMediaClient.VideoRequest.class);
        verify(client).submitVideo(video.capture());
        assertThat(video.getValue().baseUrl()).isEqualTo("https://dashscope.aliyuncs.com/api/v1");
        assertThat(video.getValue().model()).isEqualTo("wan3.0-video");
        assertThat(video.getValue().resolution()).isEqualTo("720P");
        assertThat(video.getValue().duration()).isEqualTo(5);
        assertThat(video.getValue().ratio()).isEqualTo("adaptive");
        assertThat(video.getValue().audio()).isTrue();
        assertThat(video.getValue().referenceTaskType()).isNull();
    }

    @Test
    void defaultsMissingVideoResolutionDurationAndAudio() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.submitVideo(any())).thenReturn(Mono.just(
                new DashScopeMediaClient.VideoSubmission("task-1", "request-1")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        "wan3.0-video",
                        Map.of())))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.PENDING))
                .verifyComplete();

        var video = ArgumentCaptor.forClass(DashScopeMediaClient.VideoRequest.class);
        verify(client).submitVideo(video.capture());
        assertThat(video.getValue().resolution()).isEqualTo("1080P");
        assertThat(video.getValue().duration()).isEqualTo(5);
        assertThat(video.getValue().ratio()).isNull();
        assertThat(video.getValue().audio()).isTrue();
    }

    @Test
    void submitsSmartVideoDurationAndWideRatio() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.submitVideo(any())).thenReturn(Mono.just(
                new DashScopeMediaClient.VideoSubmission("task-1", "request-1")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        "wan3.0-video",
                        Map.of("duration", -1, "ratio", "21:9", "audio", false))))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.PENDING))
                .verifyComplete();

        var video = ArgumentCaptor.forClass(DashScopeMediaClient.VideoRequest.class);
        verify(client).submitVideo(video.capture());
        assertThat(video.getValue().duration()).isEqualTo(-1);
        assertThat(video.getValue().ratio()).isEqualTo("21:9");
        assertThat(video.getValue().audio()).isFalse();
    }

    @Test
    void rejectsOutOfRangeVideoDurationBeforeCallingTheProvider() {
        for (var duration : List.of(0, 1, 31, 2.5)) {
            StepVerifier.create(mediaGateway.submit(request(
                            GenerationTask.MediaType.VIDEO,
                            GenerationTask.Operation.TEXT,
                            "wan3.0-video",
                            Map.of("resolution", "720P", "duration", duration))))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-duration-invalid");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();
        }

        verifyNoInteractions(client);
    }

    @Test
    void rejectsUnsupportedVideoResolutionBeforeCallingTheProvider() {
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        "wan3.0-video",
                        Map.of("resolution", "4K", "duration", 5))))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-resolution-unsupported");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void rejectsUnsupportedVideoRatioBeforeCallingTheProvider() {
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        "wan3.0-video",
                        Map.of("resolution", "720P", "duration", 5, "ratio", "2:1"))))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-ratio-unsupported");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void rejectsUnsupportedVideoOperationBeforeCallingTheProvider() {
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.EDIT,
                        "wan3.0-video",
                        Map.of("resolution", "720P", "duration", 5))))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-operation-unsupported");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void submitsHappyWanTextVideoWithAutomaticTaskType() {
        stubVideoChannel();
        when(client.submitVideo(any())).thenReturn(Mono.just(
                new DashScopeMediaClient.VideoSubmission("task-1", "request-1")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        "happywan-prime",
                        Map.of("resolution", "720P", "duration", 10, "ratio", "16:9", "audio", true))))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.PENDING))
                .verifyComplete();

        var video = ArgumentCaptor.forClass(DashScopeMediaClient.VideoRequest.class);
        verify(client).submitVideo(video.capture());
        assertThat(video.getValue().referenceTaskType()).isEqualTo("auto");
        assertThat(video.getValue().resolution()).isEqualTo("720P");
        assertThat(video.getValue().duration()).isEqualTo(10);
        assertThat(video.getValue().ratio()).isEqualTo("16:9");
        assertThat(video.getValue().media()).isEmpty();
    }

    @Test
    void submitsHappyWanFrameVideoWithAutomaticTaskType() {
        var first = imageAsset("file-first", "image/png");
        var last = imageAsset("file-last", "image/jpeg");
        stubVideoChannel();
        when(assets.findOwned(eq(first.id()), any())).thenReturn(Mono.just(first));
        when(assets.findOwned(eq(last.id()), any())).thenReturn(Mono.just(last));
        when(storageTransfer.readBytes(anyString(), anyInt()))
                .thenAnswer(invocation -> Mono.just(
                        ("bytes-" + invocation.getArgument(0, String.class))
                                .getBytes(StandardCharsets.UTF_8)));
        when(client.submitVideo(any())).thenReturn(Mono.just(
                new DashScopeMediaClient.VideoSubmission("task-1", "request-1")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.FRAME,
                        "happywan-prime",
                        Map.of("resolution", "1080P", "duration", 5),
                        List.of(first.id().toString(), last.id().toString()))))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.PENDING))
                .verifyComplete();

        var video = ArgumentCaptor.forClass(DashScopeMediaClient.VideoRequest.class);
        verify(client).submitVideo(video.capture());
        assertThat(video.getValue().referenceTaskType()).isEqualTo("auto");
        assertThat(video.getValue().media())
                .extracting(DashScopeMediaClient.Media::type)
                .containsExactly("first_frame", "last_frame");
    }

    @Test
    void submitsHappyWanSingleLastFrameAsLastFrame() {
        var last = imageAsset("file-last", "image/png");
        stubVideoChannel();
        when(assets.findOwned(eq(last.id()), any())).thenReturn(Mono.just(last));
        when(storageTransfer.readBytes(eq("file-last"), anyInt()))
                .thenReturn(Mono.just("last-frame-bytes".getBytes(StandardCharsets.UTF_8)));
        when(client.submitVideo(any())).thenReturn(Mono.just(
                new DashScopeMediaClient.VideoSubmission("task-1", "request-1")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.FRAME,
                        "happywan-prime",
                        Map.of("resolution", "720P", "duration", 5, "frameRole", "last"),
                        List.of(last.id().toString()))))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.PENDING))
                .verifyComplete();

        var video = ArgumentCaptor.forClass(DashScopeMediaClient.VideoRequest.class);
        verify(client).submitVideo(video.capture());
        assertThat(video.getValue().media())
                .extracting(DashScopeMediaClient.Media::type)
                .containsExactly("last_frame");
    }

    @Test
    void submitsHappyWanReferenceWithImagesVideosAndAudio() {
        var image = imageAsset("file-image", "image/png");
        var videoAsset = asset("video", "file-video", "video/mp4");
        var audioAsset = asset("audio", "file-audio", "audio/mpeg");
        stubVideoChannel();
        when(assets.findOwned(eq(image.id()), any())).thenReturn(Mono.just(image));
        when(assets.findOwned(eq(videoAsset.id()), any())).thenReturn(Mono.just(videoAsset));
        when(assets.findOwned(eq(audioAsset.id()), any())).thenReturn(Mono.just(audioAsset));
        when(storageTransfer.readBytes(eq("file-image"), anyInt()))
                .thenReturn(Mono.just("image-bytes".getBytes(StandardCharsets.UTF_8)));
        when(storageTransfer.providerSourceUrl(eq("file-video"), any())).thenReturn(Mono.just(
                new StorageSource(URI.create("https://cdn.example/reference.mp4"), Instant.now(), false)));
        when(storageTransfer.providerSourceUrl(eq("file-audio"), any())).thenReturn(Mono.just(
                new StorageSource(URI.create("https://cdn.example/reference.mp3"), Instant.now(), false)));
        when(client.submitVideo(any())).thenReturn(Mono.just(
                new DashScopeMediaClient.VideoSubmission("task-1", "request-1")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.REFERENCE,
                        "happywan-prime",
                        Map.of("resolution", "720P", "duration", 12),
                        List.of(
                                image.id().toString(),
                                videoAsset.id().toString(),
                                audioAsset.id().toString()))))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.PENDING))
                .verifyComplete();

        var video = ArgumentCaptor.forClass(DashScopeMediaClient.VideoRequest.class);
        verify(client).submitVideo(video.capture());
        assertThat(video.getValue().referenceTaskType()).isEqualTo("reference");
        assertThat(video.getValue().media())
                .extracting(DashScopeMediaClient.Media::type)
                .containsExactly("reference_image", "reference_video", "reference_audio");
        assertThat(video.getValue().media())
                .extracting(DashScopeMediaClient.Media::url)
                .contains(
                        editDataUrl("image/png", "image-bytes"),
                        "https://cdn.example/reference.mp4",
                        "https://cdn.example/reference.mp3");
    }

    @Test
    void submitsHappyWanEditWithForcedSmartDurationAndAdaptiveRatio() {
        var videoAsset = asset("video", "file-video", "video/mp4");
        var image = imageAsset("file-image", "image/png");
        var audioAsset = asset("audio", "file-audio", "audio/mpeg");
        stubVideoChannel();
        when(assets.findOwned(eq(videoAsset.id()), any())).thenReturn(Mono.just(videoAsset));
        when(assets.findOwned(eq(image.id()), any())).thenReturn(Mono.just(image));
        when(assets.findOwned(eq(audioAsset.id()), any())).thenReturn(Mono.just(audioAsset));
        when(storageTransfer.readBytes(eq("file-image"), anyInt()))
                .thenReturn(Mono.just("edit-image-bytes".getBytes(StandardCharsets.UTF_8)));
        when(storageTransfer.providerSourceUrl(eq("file-video"), any())).thenReturn(Mono.just(
                new StorageSource(URI.create("https://cdn.example/edit.mp4"), Instant.now(), false)));
        when(storageTransfer.providerSourceUrl(eq("file-audio"), any())).thenReturn(Mono.just(
                new StorageSource(URI.create("https://cdn.example/edit.mp3"), Instant.now(), false)));
        when(client.submitVideo(any())).thenReturn(Mono.just(
                new DashScopeMediaClient.VideoSubmission("task-1", "request-1")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.EDIT,
                        "happywan-prime",
                        Map.of("resolution", "720P", "duration", 10, "ratio", "16:9"),
                        List.of(
                                videoAsset.id().toString(),
                                image.id().toString(),
                                audioAsset.id().toString()))))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.PENDING))
                .verifyComplete();

        var video = ArgumentCaptor.forClass(DashScopeMediaClient.VideoRequest.class);
        verify(client).submitVideo(video.capture());
        assertThat(video.getValue().referenceTaskType()).isEqualTo("edit");
        assertThat(video.getValue().duration()).isEqualTo(-1);
        assertThat(video.getValue().ratio()).isEqualTo("adaptive");
        assertThat(video.getValue().media())
                .extracting(DashScopeMediaClient.Media::type)
                .containsExactly("reference_video", "reference_image", "reference_audio");
    }

    @Test
    void submitsHappyWanContinueWithAdaptiveRatio() {
        var videoAsset = asset("video", "file-video", "video/mp4");
        stubVideoChannel();
        when(assets.findOwned(eq(videoAsset.id()), any())).thenReturn(Mono.just(videoAsset));
        when(storageTransfer.providerSourceUrl(eq("file-video"), any())).thenReturn(Mono.just(
                new StorageSource(URI.create("https://cdn.example/continue.mp4"), Instant.now(), false)));
        when(client.submitVideo(any())).thenReturn(Mono.just(
                new DashScopeMediaClient.VideoSubmission("task-1", "request-1")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.CONTINUE,
                        "happywan-prime",
                        Map.of("resolution", "720P", "duration", 8, "ratio", "16:9"),
                        List.of(videoAsset.id().toString()))))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.PENDING))
                .verifyComplete();

        var video = ArgumentCaptor.forClass(DashScopeMediaClient.VideoRequest.class);
        verify(client).submitVideo(video.capture());
        assertThat(video.getValue().referenceTaskType()).isEqualTo("extend");
        assertThat(video.getValue().duration()).isEqualTo(8);
        assertThat(video.getValue().ratio()).isEqualTo("adaptive");
        assertThat(video.getValue().media())
                .extracting(DashScopeMediaClient.Media::type)
                .containsExactly("reference_video");
    }

    @Test
    void submitsHappyWanMotionAsImageAndVideoReference() {
        var image = imageAsset("file-image", "image/png");
        var videoAsset = asset("video", "file-video", "video/mp4");
        stubVideoChannel();
        when(assets.findOwned(eq(image.id()), any())).thenReturn(Mono.just(image));
        when(assets.findOwned(eq(videoAsset.id()), any())).thenReturn(Mono.just(videoAsset));
        when(storageTransfer.readBytes(eq("file-image"), anyInt()))
                .thenReturn(Mono.just("image-bytes".getBytes(StandardCharsets.UTF_8)));
        when(storageTransfer.providerSourceUrl(eq("file-video"), any())).thenReturn(Mono.just(
                new StorageSource(URI.create("https://cdn.example/motion.mp4"), Instant.now(), false)));
        when(client.submitVideo(any())).thenReturn(Mono.just(
                new DashScopeMediaClient.VideoSubmission("task-1", "request-1")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.MOTION,
                        "happywan-prime",
                        Map.of("resolution", "720P", "duration", 6, "ratio", "9:16"),
                        List.of(image.id().toString(), videoAsset.id().toString()))))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.PENDING))
                .verifyComplete();

        var video = ArgumentCaptor.forClass(DashScopeMediaClient.VideoRequest.class);
        verify(client).submitVideo(video.capture());
        assertThat(video.getValue().referenceTaskType()).isEqualTo("reference");
        assertThat(video.getValue().ratio()).isEqualTo("adaptive");
        assertThat(video.getValue().media())
                .extracting(DashScopeMediaClient.Media::type)
                .containsExactly("reference_image", "reference_video");
    }

    @Test
    void acceptsHappyWanDurationUpToFortyFiveSeconds() {
        stubVideoChannel();
        when(client.submitVideo(any())).thenReturn(Mono.just(
                new DashScopeMediaClient.VideoSubmission("task-1", "request-1")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        "happywan-prime",
                        Map.of("duration", 45))))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.PENDING))
                .verifyComplete();
    }

    @Test
    void rejectsHappyWanDurationAboveFortyFiveSeconds() {
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        "happywan-prime",
                        Map.of("duration", 46))))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-duration-invalid");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void rejectsHappyWanEditWithoutAReferenceVideo() {
        var image = imageAsset("file-image", "image/png");
        when(assets.findOwned(eq(image.id()), any())).thenReturn(Mono.just(image));
        when(storageTransfer.readBytes(eq("file-image"), anyInt()))
                .thenReturn(Mono.just("image-bytes".getBytes(StandardCharsets.UTF_8)));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.EDIT,
                        "happywan-prime",
                        Map.of("duration", 5),
                        List.of(image.id().toString()))))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-video-input-invalid");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void rejectsHappyWanContinueWithANonVideoInput() {
        var image = imageAsset("file-image", "image/png");
        when(assets.findOwned(eq(image.id()), any())).thenReturn(Mono.just(image));
        when(storageTransfer.readBytes(eq("file-image"), anyInt()))
                .thenReturn(Mono.just("image-bytes".getBytes(StandardCharsets.UTF_8)));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.CONTINUE,
                        "happywan-prime",
                        Map.of("duration", 5),
                        List.of(image.id().toString()))))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-video-input-invalid");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void rejectsHappyWanMotionWithoutBothAnImageAndAVideo() {
        var first = imageAsset("file-first", "image/png");
        var second = imageAsset("file-second", "image/png");
        when(assets.findOwned(eq(first.id()), any())).thenReturn(Mono.just(first));
        when(assets.findOwned(eq(second.id()), any())).thenReturn(Mono.just(second));
        when(storageTransfer.readBytes(anyString(), anyInt()))
                .thenReturn(Mono.just("image-bytes".getBytes(StandardCharsets.UTF_8)));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.MOTION,
                        "happywan-prime",
                        Map.of("duration", 5),
                        List.of(first.id().toString(), second.id().toString()))))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-video-input-invalid");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void submitsSpeechAndDownloadsTheWavResult() {
        var bytes = "speech-bytes".getBytes(StandardCharsets.UTF_8);
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.speech(any())).thenReturn(Mono.just(new DashScopeMediaClient.SpeechResult(
                "request-1", "https://cdn.example/speech.wav", null)));
        when(http.getBinaryStream(eq(URI.create("https://cdn.example/speech.wav")), any(Duration.class)))
                .thenReturn(Flux.just(buffer(bytes)));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.AUDIO,
                        GenerationTask.Operation.SPEECH,
                        "qwen-audio-3.1-tts-plus",
                        Map.of(
                                "voiceId", "platform-voice-id",
                                "format", "wav",
                                "rate", 1.2,
                                "volume", 80,
                                "language", "zh",
                                "instruction", "温柔一些"),
                        "Cherry")))
                .assertNext(submission -> {
                    assertThat(submission.state().phase()).isEqualTo(MediaGenerationGateway.Phase.SUCCEEDED);
                    var asset = submission.state().result().assets().getFirst();
                    assertThat(asset.originalName()).isEqualTo("speech-request-1.wav");
                    assertThat(asset.contentType()).isEqualTo("audio/wav");
                    assertThat(readBytes(asset.body())).isEqualTo(bytes);
                })
                .verifyComplete();

        var speech = ArgumentCaptor.forClass(DashScopeMediaClient.SpeechRequest.class);
        verify(client).speech(speech.capture());
        assertThat(speech.getValue().model()).isEqualTo("qwen-audio-3.1-tts-plus");
        assertThat(speech.getValue().text()).isEqualTo("prompt");
        assertThat(speech.getValue().voice()).isEqualTo("Cherry");
        assertThat(speech.getValue().format()).isEqualTo("wav");
        assertThat(speech.getValue().rate()).isEqualTo(1.2);
        assertThat(speech.getValue().volume()).isEqualTo(80);
        assertThat(speech.getValue().language()).isEqualTo("zh");
        assertThat(speech.getValue().instruction()).isEqualTo("温柔一些");
    }

    @Test
    void rejectsStreamingSpeechBeforeCallingTheProvider() {
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.AUDIO,
                        GenerationTask.Operation.SPEECH,
                        "qwen-audio-3.1-tts-plus",
                        Map.of("voiceId", "platform-voice-id", "stream", true),
                        "Cherry")))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-provider-speech-stream-unsupported");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void rejectsSpeechWithoutProviderVoiceBeforeCallingTheProvider() {
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.AUDIO,
                        GenerationTask.Operation.SPEECH,
                        "qwen-audio-3.1-tts-plus",
                        Map.of("voiceId", "platform-voice-id"),
                        (String) null)))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-voice-required");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void rejectsUnsupportedSpeechFormatBeforeCallingTheProvider() {
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.AUDIO,
                        GenerationTask.Operation.SPEECH,
                        "qwen-audio-3.1-tts-plus",
                        Map.of("voiceId", "platform-voice-id", "format", "mp3"),
                        "Cherry")))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-audio-format-unsupported");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void rejectsUnsupportedSpeechOperationBeforeCallingTheProvider() {
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.AUDIO,
                        GenerationTask.Operation.TEXT,
                        "qwen-audio-3.1-tts-plus",
                        Map.of("voiceId", "platform-voice-id"),
                        "Cherry")))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-operation-unsupported");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void downloadsTheVideoResultWhenTheProviderSucceeds() {
        var bytes = "video-bytes".getBytes(StandardCharsets.UTF_8);
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.videoTask(any())).thenReturn(Mono.just(new DashScopeMediaClient.VideoTask(
                "task-1", "SUCCEEDED", "https://cdn.example/video.mp4", null, null)));
        when(http.getBinaryStream(eq(URI.create("https://cdn.example/video.mp4")), any(Duration.class)))
                .thenReturn(Flux.just(buffer(bytes)));

        StepVerifier.create(mediaGateway.find(reference("task-1")))
                .assertNext(state -> {
                    assertThat(state.phase()).isEqualTo(MediaGenerationGateway.Phase.SUCCEEDED);
                    var asset = state.result().assets().getFirst();
                    assertThat(asset.originalName()).isEqualTo("video.mp4");
                    assertThat(asset.contentType()).isEqualTo("video/mp4");
                    assertThat(readBytes(asset.body())).isEqualTo(bytes);
                })
                .verifyComplete();
    }

    @Test
    void mapsPendingAndRunningVideoStates() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.videoTask(any())).thenReturn(
                Mono.just(new DashScopeMediaClient.VideoTask("task-1", "PENDING", null, null, null)),
                Mono.just(new DashScopeMediaClient.VideoTask("task-1", "RUNNING", null, null, null)));

        StepVerifier.create(mediaGateway.find(reference("task-1")))
                .assertNext(state -> assertThat(state.phase()).isEqualTo(MediaGenerationGateway.Phase.PENDING))
                .verifyComplete();
        StepVerifier.create(mediaGateway.find(reference("task-1")))
                .assertNext(state -> assertThat(state.phase()).isEqualTo(MediaGenerationGateway.Phase.RUNNING))
                .verifyComplete();
    }

    @Test
    void mapsFailedAndUnknownVideoStates() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.videoTask(any())).thenReturn(
                Mono.just(new DashScopeMediaClient.VideoTask(
                        "task-1", "FAILED", null, "InvalidParameter", "bad prompt")),
                Mono.just(new DashScopeMediaClient.VideoTask("task-1", "mystery", null, null, null)));

        StepVerifier.create(mediaGateway.find(reference("task-1")))
                .assertNext(state -> {
                    assertThat(state.phase()).isEqualTo(MediaGenerationGateway.Phase.FAILED);
                    assertThat(state.errorCode()).isEqualTo("InvalidParameter");
                    assertThat(state.errorMessage()).isEqualTo("bad prompt");
                })
                .verifyComplete();
        StepVerifier.create(mediaGateway.find(reference("task-1")))
                .assertNext(state -> {
                    assertThat(state.phase()).isEqualTo(MediaGenerationGateway.Phase.UNKNOWN);
                    assertThat(state.errorCode()).isEqualTo("generation-provider-task-unknown");
                })
                .verifyComplete();
    }

    @Test
    void reportsAMissingVideoUrlAsFailure() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.videoTask(any())).thenReturn(Mono.just(
                new DashScopeMediaClient.VideoTask("task-1", "SUCCEEDED", null, null, null)));

        StepVerifier.create(mediaGateway.find(reference("task-1")))
                .assertNext(state -> {
                    assertThat(state.phase()).isEqualTo(MediaGenerationGateway.Phase.FAILED);
                    assertThat(state.errorCode()).isEqualTo("generation-provider-result-missing");
                })
                .verifyComplete();
    }

    @Test
    void returnsUnknownForImagesAndMissingVideoTaskIds() {
        StepVerifier.create(mediaGateway.find(new MediaGenerationGateway.Reference(
                        "client-1", null, null, CHANNEL_ID, MODEL_ID, "qwen-image",
                        GenerationTask.MediaType.IMAGE)))
                .assertNext(state -> assertThat(state.phase()).isEqualTo(MediaGenerationGateway.Phase.UNKNOWN))
                .verifyComplete();
        StepVerifier.create(mediaGateway.find(new MediaGenerationGateway.Reference(
                        "client-1", null, null, CHANNEL_ID, MODEL_ID, "wan3.0-video",
                        GenerationTask.MediaType.VIDEO)))
                .assertNext(state -> assertThat(state.phase()).isEqualTo(MediaGenerationGateway.Phase.UNKNOWN))
                .verifyComplete();

        verifyNoInteractions(client);
    }

    @Test
    void cancelsTheVideoTask() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.cancelVideo(any())).thenReturn(Mono.empty());

        StepVerifier.create(mediaGateway.cancel(reference("task-1"))).verifyComplete();

        var reference = ArgumentCaptor.forClass(DashScopeMediaClient.VideoReference.class);
        verify(client).cancelVideo(reference.capture());
        assertThat(reference.getValue().taskId()).isEqualTo("task-1");
        assertThat(reference.getValue().apiKey()).isEqualTo("secret");
    }

    @Test
    void ignoresCancellationWithoutAProviderTaskId() {
        StepVerifier.create(mediaGateway.cancel(reference(null))).verifyComplete();

        verifyNoInteractions(client);
    }

    @Test
    void rejectsMissingInactiveAndForeignChannels() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.empty());
        StepVerifier.create(mediaGateway.submit(imageRequest()))
                .expectErrorSatisfies(error -> assertThat(failure(error).code())
                        .isEqualTo("generation-provider-channel-not-found"))
                .verify();

        channel.setStatus("disabled");
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        StepVerifier.create(mediaGateway.submit(imageRequest()))
                .expectErrorSatisfies(error -> assertThat(failure(error).code())
                        .isEqualTo("generation-provider-channel-unavailable"))
                .verify();

        channel.setStatus("active");
        channel.setProvider("minimax");
        StepVerifier.create(mediaGateway.submit(imageRequest()))
                .expectErrorSatisfies(error -> assertThat(failure(error).code())
                        .isEqualTo("generation-provider-channel-unavailable"))
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void rejectsChannelsWithoutApiKeys() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(Map.of()));

        StepVerifier.create(mediaGateway.submit(imageRequest()))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-provider-credentials-missing");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verifyNoInteractions(client);
    }

    @Test
    void mapsProviderErrorsToSentRequests() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.image(any())).thenReturn(Mono.error(new IllegalStateException("boom")));

        StepVerifier.create(mediaGateway.submit(imageRequest()))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code()).isEqualTo("generation-provider-request-failed");
                    assertThat(failure.requestSent()).isTrue();
                })
                .verify();
    }

    @Test
    void mapsProviderRateLimitsToNotSentFailures() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(client.image(any())).thenReturn(Mono.error(
                new com.alibaba.dashscope.exception.ApiException(Status.builder()
                        .statusCode(429)
                        .code("Throttling")
                        .message("Requests rate limit exceeded")
                        .build())));

        StepVerifier.create(mediaGateway.submit(imageRequest()))
                .expectErrorSatisfies(error -> {
                    var failure = failure(error);
                    assertThat(failure.code())
                            .isEqualTo(MediaGenerationGateway.RATE_LIMITED_CODE);
                    assertThat(failure.getMessage())
                            .isEqualTo(MediaGenerationGateway.RATE_LIMITED_MESSAGE);
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();
    }

    @Test
    void buildsAWan3PayloadWithoutLegacyAudioFields() {
        var param = SdkDashScopeMediaClient.Wan3VideoParam.builder()
                .apiKey("secret")
                .model("wan3.0-video")
                .prompt("a cat")
                .resolution("720P")
                .duration(5)
                .ratio("adaptive")
                .audio(true)
                .build();

        var body = param.getHttpBody();
        var input = body.getAsJsonObject("input");
        var parameters = body.getAsJsonObject("parameters");

        assertThat(input.has("extend_prompt")).isFalse();
        assertThat(input.get("prompt").getAsString()).isEqualTo("a cat");
        assertThat(parameters.has("with_audio")).isFalse();
        assertThat(parameters.get("audio").getAsBoolean()).isTrue();
        assertThat(parameters.get("resolution").getAsString()).isEqualTo("720P");
        assertThat(parameters.get("duration").getAsInt()).isEqualTo(5);
        assertThat(parameters.get("ratio").getAsString()).isEqualTo("adaptive");
    }

    private MediaGenerationGateway.Request imageRequest() {
        return request(
                GenerationTask.MediaType.IMAGE,
                GenerationTask.Operation.TEXT,
                "qwen-image-3.0-pro",
                Map.of("size", "1328*1328"));
    }

    private void stubVideoChannel() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
    }

    private static MediaGenerationGateway.Reference reference(String taskId) {
        return new MediaGenerationGateway.Reference(
                "client-1", taskId, "request-1", CHANNEL_ID, MODEL_ID, "wan3.0-video",
                GenerationTask.MediaType.VIDEO);
    }

    private static MediaGenerationGateway.Request request(
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation,
            String providerModel,
            Map<String, Object> settings) {
        return request(mediaType, operation, providerModel, settings, List.of(), null);
    }

    private static MediaGenerationGateway.Request request(
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation,
            String providerModel,
            Map<String, Object> settings,
            String providerVoice) {
        return request(
                mediaType, operation, providerModel, settings, List.of(), providerVoice);
    }

    private static MediaGenerationGateway.Request request(
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation,
            String providerModel,
            Map<String, Object> settings,
            List<String> inputAssetIds) {
        return request(
                mediaType, operation, providerModel, settings, inputAssetIds, null);
    }

    private static MediaGenerationGateway.Request request(
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation,
            String providerModel,
            Map<String, Object> settings,
            List<String> inputAssetIds,
            String providerVoice) {
        return new MediaGenerationGateway.Request(
                OWNER_ID.toString(),
                "workspace-1",
                "client-1",
                UUID.randomUUID(),
                UUID.randomUUID(),
                CHANNEL_ID,
                MODEL_ID,
                providerModel,
                mediaType,
                operation,
                "prompt",
                settings,
                inputAssetIds,
                null,
                providerVoice);
    }

    private static Asset imageAsset(String storageFileId, String contentType) {
        return asset("image", storageFileId, contentType);
    }

    private static Asset asset(String kind, String storageFileId, String contentType) {
        return new Asset(
                UUID.randomUUID(),
                OWNER_ID.toString(),
                "workspace-1",
                kind,
                "upload",
                storageFileId,
                null,
                null,
                "input.png",
                null,
                null,
                Map.of(),
                contentType,
                null,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                "active",
                Instant.EPOCH,
                Instant.EPOCH);
    }

    private static DashScopeMediaClient.ImageResult editResult() {
        var bytes = "edited-image".getBytes(StandardCharsets.UTF_8);
        return new DashScopeMediaClient.ImageResult(
                "edit-request",
                List.of(new DashScopeMediaClient.ImageContent(
                        null, editDataUrl("image/png", bytes))));
    }

    private static String editDataUrl(String contentType, String text) {
        return editDataUrl(contentType, text.getBytes(StandardCharsets.UTF_8));
    }

    private static String editDataUrl(String contentType, byte[] bytes) {
        return "data:" + contentType + ";base64,"
                + Base64.getEncoder().encodeToString(bytes);
    }

    private static MediaGenerationGateway.Failure failure(Throwable error) {
        assertThat(error).isInstanceOf(MediaGenerationGateway.Failure.class);
        return (MediaGenerationGateway.Failure) error;
    }

    private static DataBuffer buffer(byte[] bytes) {
        return DefaultDataBufferFactory.sharedInstance.wrap(bytes);
    }

    private static byte[] readBytes(Flux<DataBuffer> body) {
        var buffer = DataBufferUtils.join(body).block();
        try {
            var bytes = new byte[buffer.readableByteCount()];
            buffer.read(bytes);
            return bytes;
        } finally {
            DataBufferUtils.release(buffer);
        }
    }
}
