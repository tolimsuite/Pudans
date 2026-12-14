package cn.tolim.pudans.core.creation.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.ai.dto.AiImage;
import cn.tolim.pudans.contract.ai.dto.AiImageGenerationRequest;
import cn.tolim.pudans.contract.ai.dto.AiImageGenerationResult;
import cn.tolim.pudans.contract.ai.dto.AiVideoContent;
import cn.tolim.pudans.contract.ai.dto.AiVideoGenerationRequest;
import cn.tolim.pudans.contract.ai.dto.AiVideoGenerationTask;
import cn.tolim.pudans.contract.ai.dto.AiVideoTaskContent;
import cn.tolim.pudans.contract.ai.dto.AiVideoTaskSubmitted;
import cn.tolim.pudans.contract.creation.Asset;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.core.ai.gateway.AiChannelSecrets;
import cn.tolim.pudans.core.ai.provider.AiProviderHttp;
import cn.tolim.pudans.core.ai.provider.minimax.MiniMaxGateway;
import cn.tolim.pudans.core.storage.StorageTransfer;
import cn.tolim.pudans.core.storage.driver.StorageSource;
import cn.tolim.pudans.core.storage.driver.StorageSourceOptions;
import cn.tolim.pudans.infra.r2dbc.ai.AiChannelEntity;
import cn.tolim.pudans.infra.r2dbc.ai.AiChannelRepository;
import cn.tolim.pudans.infra.r2dbc.creation.AssetRepository;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class MiniMaxMediaGenerationGatewayTest {

    private static final UUID CHANNEL_ID = UUID.randomUUID();

    private static final UUID MODEL_ID = UUID.randomUUID();

    private static final UUID OWNER_ID = UUID.randomUUID();

    private static final Map<String, String> CREDENTIALS = Map.of("apiKey", "secret");

    @Mock
    MiniMaxGateway gateway;

    @Mock
    AiChannelRepository channels;

    @Mock
    AiChannelSecrets secrets;

    @Mock
    AssetRepository assets;

    @Mock
    StorageTransfer storageTransfer;

    @Mock
    AiProviderHttp http;

    private MiniMaxMediaGenerationGateway mediaGateway;

    private AiChannelEntity channel;

    @BeforeEach
    void setUp() {
        mediaGateway = new MiniMaxMediaGenerationGateway(
                gateway, channels, secrets, assets, storageTransfer, http);
        channel = new AiChannelEntity();
        channel.setId(CHANNEL_ID);
        channel.setProvider("minimax");
        channel.setStatus("active");
        channel.setBaseUrl("https://api.minimax.cn");
    }

    @Test
    void submitsTextToImageAndDownloadsTheProviderResult() {
        var bytes = "image-bytes".getBytes(StandardCharsets.UTF_8);
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(gateway.imageGenerations(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiImageGenerationResult(
                        1L,
                        List.of(new AiImage("https://cdn.example/image.png", null, null, null, null)),
                        "png",
                        null,
                        "request-1")));
        when(http.getBinaryStream(eq(URI.create("https://cdn.example/image.png")), any(Duration.class)))
                .thenReturn(Flux.just(buffer(bytes)));

        var result = mediaGateway.submit(request(
                GenerationTask.MediaType.IMAGE,
                GenerationTask.Operation.TEXT,
                List.of(),
                Map.of("quantity", 2, "ratio", "16:9")));

        StepVerifier.create(result)
                .assertNext(submission -> {
                    assertThat(submission.channelId()).isEqualTo(CHANNEL_ID);
                    assertThat(submission.state().phase()).isEqualTo(MediaGenerationGateway.Phase.SUCCEEDED);
                    assertThat(submission.state().providerTaskId()).isEqualTo("request-1");
                    assertThat(submission.state().result().assets()).hasSize(1);
                    var asset = submission.state().result().assets().getFirst();
                    assertThat(asset.providerAssetId()).isEqualTo("request-1-0");
                    assertThat(asset.contentType()).isEqualTo("image/png");
                    assertThat(readBytes(asset.body())).isEqualTo(bytes);
                })
                .verifyComplete();

        var body = ArgumentCaptor.forClass(AiImageGenerationRequest.class);
        verify(gateway).imageGenerations(eq(channel), eq(CREDENTIALS), body.capture());
        assertThat(body.getValue().n()).isEqualTo(2);
        assertThat(body.getValue().aspectRatio()).isEqualTo("16:9");
        assertThat(body.getValue().area()).isEqualTo("4K");
        verify(gateway, never()).imageEdits(any(), any(), any());
    }

    @Test
    void defaultsImageAreaAndRatioToOfficialValues() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(gateway.imageGenerations(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiImageGenerationResult(
                        1L,
                        List.of(new AiImage(
                                null,
                                Base64.getEncoder().encodeToString(
                                        "image".getBytes(StandardCharsets.UTF_8)),
                                null,
                                null,
                                null)),
                        "png",
                        null,
                        "request-default")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of())))
                .expectNextCount(1)
                .verifyComplete();

        var body = ArgumentCaptor.forClass(AiImageGenerationRequest.class);
        verify(gateway).imageGenerations(eq(channel), eq(CREDENTIALS), body.capture());
        assertThat(body.getValue().area()).isEqualTo("4K");
        assertThat(body.getValue().aspectRatio()).isEqualTo("auto");
    }

    @Test
    void submitsTheMaximumSupportedImageQuantity() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(gateway.imageGenerations(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiImageGenerationResult(
                        1L,
                        List.of(new AiImage(
                                null,
                                Base64.getEncoder().encodeToString(
                                        "image".getBytes(StandardCharsets.UTF_8)),
                                null,
                                null,
                                null)),
                        "png",
                        null,
                        "request-10")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("quantity", 10))))
                .assertNext(submission -> assertThat(submission.state().phase())
                        .isEqualTo(MediaGenerationGateway.Phase.SUCCEEDED))
                .verifyComplete();

        var body = ArgumentCaptor.forClass(AiImageGenerationRequest.class);
        verify(gateway).imageGenerations(eq(channel), eq(CREDENTIALS), body.capture());
        assertThat(body.getValue().n()).isEqualTo(10);
    }

    @Test
    void rejectsImageQuantityAboveTheProviderLimitBeforeCallingIt() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("quantity", 11))))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(MediaGenerationGateway.Failure.class);
                    var failure = (MediaGenerationGateway.Failure) error;
                    assertThat(failure.code()).isEqualTo("generation-quantity-invalid");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verify(gateway, never()).imageGenerations(any(), any(), any());
        verify(gateway, never()).imageEdits(any(), any(), any());
    }

    @Test
    void submitsImageEditWithTheRealInputAsset() {
        var assetId = UUID.randomUUID();
        var inputBytes = "input-image".getBytes(StandardCharsets.UTF_8);
        var outputBytes = "output-image".getBytes(StandardCharsets.UTF_8);
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(assets.findOwned(assetId, new RequestIdentity(OWNER_ID.toString(), "workspace-1")))
                .thenReturn(Mono.just(asset(assetId, "storage-1", "image/jpeg")));
        when(storageTransfer.readBytes("storage-1", 100 * 1024 * 1024))
                .thenReturn(Mono.just(inputBytes));
        when(gateway.imageEdits(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiImageGenerationResult(
                        1L,
                        List.of(new AiImage(
                                null,
                                Base64.getEncoder().encodeToString(outputBytes),
                                null,
                                null,
                                null)),
                        "png",
                        null,
                        "request-2")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.REFERENCE,
                        List.of(assetId.toString()),
                        Map.of())))
                .assertNext(submission -> {
                    assertThat(submission.state().phase()).isEqualTo(MediaGenerationGateway.Phase.SUCCEEDED);
                    assertThat(readBytes(submission.state().result().assets().getFirst().body()))
                            .isEqualTo(outputBytes);
                })
                .verifyComplete();

        var body = ArgumentCaptor.forClass(AiImageGenerationRequest.class);
        verify(gateway).imageEdits(eq(channel), eq(CREDENTIALS), body.capture());
        assertThat(body.getValue().images()).hasSize(1);
        assertThat(body.getValue().images().getFirst().imageUrl())
                .startsWith("data:image/jpeg;base64,");
        verify(gateway, never()).imageGenerations(any(), any(), any());
    }

    @Test
    void submitsImageEditWithAnInputNormalizedToTheProviderMinimum() throws Exception {
        var assetId = UUID.randomUUID();
        var inputBytes = png(216, 384);
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(assets.findOwned(assetId, identity()))
                .thenReturn(Mono.just(asset(assetId, "storage-1", "image/png")));
        when(storageTransfer.readBytes("storage-1", 100 * 1024 * 1024))
                .thenReturn(Mono.just(inputBytes));
        when(gateway.imageEdits(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiImageGenerationResult(
                        1L,
                        List.of(new AiImage(null, "b3V0cHV0", null, null, null)),
                        "png",
                        null,
                        "request-normalized")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.IMAGE,
                        GenerationTask.Operation.REFERENCE,
                        List.of(assetId.toString()),
                        Map.of())))
                .expectNextCount(1)
                .verifyComplete();

        var body = ArgumentCaptor.forClass(AiImageGenerationRequest.class);
        verify(gateway).imageEdits(eq(channel), eq(CREDENTIALS), body.capture());
        var dataUrl = body.getValue().images().getFirst().imageUrl();
        assertThat(dataUrl).startsWith("data:image/png;base64,");
        var image = ImageIO.read(new ByteArrayInputStream(
                Base64.getDecoder().decode(dataUrl.substring(dataUrl.indexOf(',') + 1))));
        assertThat(image.getWidth()).isEqualTo(256);
        assertThat(image.getHeight()).isEqualTo(455);
    }

    @Test
    void submitsVideoAndMapsTheProviderTaskState() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(gateway.videoGeneration(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiVideoTaskSubmitted("task-1")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("resolution", "768P", "duration", 5, "ratio", "16:9"))))
                .assertNext(submission -> {
                    assertThat(submission.providerTaskId()).isEqualTo("task-1");
                    assertThat(submission.state().phase()).isEqualTo(MediaGenerationGateway.Phase.PENDING);
                })
                .verifyComplete();

        var body = ArgumentCaptor.forClass(AiVideoGenerationRequest.class);
        verify(gateway).videoGeneration(eq(channel), eq(CREDENTIALS), body.capture());
        assertThat(body.getValue().resolution()).isEqualTo("768P");
        assertThat(body.getValue().duration()).isEqualTo(5);
        assertThat(body.getValue().ratio()).isEqualTo("16:9");
        assertThat(body.getValue().generateAudio()).isTrue();
    }

    @Test
    void defaultsVideoAudioToTrueAndPreservesExplicitSilence() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(gateway.videoGeneration(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiVideoTaskSubmitted("task-audio")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("resolution", "768P", "duration", 5))))
                .expectNextCount(1)
                .verifyComplete();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("resolution", "768P", "duration", 5, "audio", false))))
                .expectNextCount(1)
                .verifyComplete();

        var body = ArgumentCaptor.forClass(AiVideoGenerationRequest.class);
        verify(gateway, org.mockito.Mockito.times(2))
                .videoGeneration(eq(channel), eq(CREDENTIALS), body.capture());
        assertThat(body.getAllValues())
                .extracting(AiVideoGenerationRequest::generateAudio)
                .containsExactly(true, false);
    }

    @Test
    void rejectsUnknownVideoResolutionBeforeCallingTheProvider() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("resolution", "4K", "duration", 5))))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(MediaGenerationGateway.Failure.class);
                    var failure = (MediaGenerationGateway.Failure) error;
                    assertThat(failure.code()).isEqualTo("generation-resolution-unsupported");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        verify(gateway, never()).videoGeneration(any(), any(), any());
    }

    @Test
    void defaultsVideoResolutionTo768P() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(gateway.videoGeneration(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiVideoTaskSubmitted("task-default")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("duration", 5))))
                .assertNext(submission -> assertThat(submission.providerTaskId())
                        .isEqualTo("task-default"))
                .verifyComplete();

        var body = ArgumentCaptor.forClass(AiVideoGenerationRequest.class);
        verify(gateway).videoGeneration(eq(channel), eq(CREDENTIALS), body.capture());
        assertThat(body.getValue().resolution()).isEqualTo("768P");
    }

    @Test
    void enforcesPerModelVideoResolutionBounds() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(gateway.videoGeneration(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiVideoTaskSubmitted("task-highspeed")));

        StepVerifier.create(mediaGateway.submit(request(
                        "MiniMax-H3-Highspeed",
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("resolution", "480P", "duration", 5))))
                .assertNext(submission -> assertThat(submission.providerTaskId())
                        .isEqualTo("task-highspeed"))
                .verifyComplete();

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("resolution", "480P", "duration", 5))))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(MediaGenerationGateway.Failure.class);
                    var failure = (MediaGenerationGateway.Failure) error;
                    assertThat(failure.code()).isEqualTo("generation-resolution-unsupported");
                    assertThat(failure.requestSent()).isFalse();
                })
                .verify();

        StepVerifier.create(mediaGateway.submit(request(
                        "MiniMax-H3-Highspeed",
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("resolution", "2K", "duration", 5))))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOf(MediaGenerationGateway.Failure.class)
                        .hasMessageContaining("视频分辨率"))
                .verify();

        var body = ArgumentCaptor.forClass(AiVideoGenerationRequest.class);
        verify(gateway).videoGeneration(eq(channel), eq(CREDENTIALS), body.capture());
        assertThat(body.getValue().resolution()).isEqualTo("480P");
    }

    @Test
    void enforcesPerModelVideoDurationBounds() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(gateway.videoGeneration(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiVideoTaskSubmitted("task-long")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("resolution", "2K", "duration", 15))))
                .assertNext(submission -> assertThat(submission.providerTaskId()).isEqualTo("task-long"))
                .verifyComplete();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("resolution", "2K", "duration", 16))))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOf(MediaGenerationGateway.Failure.class)
                        .hasMessageContaining("4 到 15"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        "MiniMax-H3-Max",
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("resolution", "768P", "duration", 4))))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOf(MediaGenerationGateway.Failure.class)
                        .hasMessageContaining("5 到 15"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("resolution", "768P"))))
                .assertNext(submission -> assertThat(submission.providerTaskId()).isEqualTo("task-long"))
                .verifyComplete();
        StepVerifier.create(mediaGateway.submit(request(
                        "MiniMax-H3-Max",
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        List.of(),
                        Map.of("resolution", "768P"))))
                .assertNext(submission -> assertThat(submission.providerTaskId()).isEqualTo("task-long"))
                .verifyComplete();

        var body = ArgumentCaptor.forClass(AiVideoGenerationRequest.class);
        verify(gateway, org.mockito.Mockito.times(3))
                .videoGeneration(eq(channel), eq(CREDENTIALS), body.capture());
        assertThat(body.getAllValues())
                .extracting(AiVideoGenerationRequest::duration)
                .containsExactly(15, 4, 5);
    }

    @Test
    void submitsVideoReferenceWithShortLivedVideoAndAudioSources() {
        var imageId = UUID.randomUUID();
        var videoId = UUID.randomUUID();
        var audioId = UUID.randomUUID();
        var imageBytes = "reference-image".getBytes(StandardCharsets.UTF_8);
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(assets.findOwned(imageId, identity())).thenReturn(Mono.just(
                asset(imageId, "image", "storage-image", "image/png", "frame.png")));
        when(assets.findOwned(videoId, identity())).thenReturn(Mono.just(
                asset(videoId, "video", "storage-video", "video/mp4", "clip.mp4")));
        when(assets.findOwned(audioId, identity())).thenReturn(Mono.just(
                asset(audioId, "audio", "storage-audio", "audio/mpeg", "voice.mp3")));
        when(storageTransfer.readBytes("storage-image", 100 * 1024 * 1024))
                .thenReturn(Mono.just(imageBytes));
        when(storageTransfer.providerSourceUrl(eq("storage-video"), any(StorageSourceOptions.class)))
                .thenReturn(Mono.just(new StorageSource(
                        URI.create("https://cdn.example/clip.mp4"), null, false)));
        when(storageTransfer.providerSourceUrl(eq("storage-audio"), any(StorageSourceOptions.class)))
                .thenReturn(Mono.just(new StorageSource(
                        URI.create("https://cdn.example/voice.mp3"), null, false)));
        when(gateway.videoGeneration(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiVideoTaskSubmitted("task-reference")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.REFERENCE,
                        List.of(imageId.toString(), videoId.toString(), audioId.toString()),
                        Map.of())))
                .assertNext(submission -> assertThat(submission.providerTaskId())
                        .isEqualTo("task-reference"))
                .verifyComplete();

        var body = ArgumentCaptor.forClass(AiVideoGenerationRequest.class);
        verify(gateway).videoGeneration(eq(channel), eq(CREDENTIALS), body.capture());
        var content = body.getValue().content();
        assertThat(content).extracting(AiVideoContent::type)
                .containsExactly("text", "image_url", "video_url", "audio_url");
        assertThat(content.get(1).role()).isEqualTo("reference_image");
        assertThat(content.get(1).imageUrl().url()).startsWith("data:image/png;base64,");
        assertThat(content.get(2).role()).isEqualTo("reference_video");
        assertThat(content.get(2).videoUrl().url()).isEqualTo("https://cdn.example/clip.mp4");
        assertThat(content.get(3).role()).isEqualTo("reference_audio");
        assertThat(content.get(3).audioUrl().url()).isEqualTo("https://cdn.example/voice.mp3");

        var options = ArgumentCaptor.forClass(StorageSourceOptions.class);
        verify(storageTransfer, org.mockito.Mockito.times(2))
                .providerSourceUrl(anyString(), options.capture());
        assertThat(options.getAllValues()).containsExactly(
                new StorageSourceOptions(true, "clip.mp4", Duration.ofMinutes(30)),
                new StorageSourceOptions(true, "voice.mp3", Duration.ofMinutes(30)));
    }

    @Test
    void submitsVideoEditAndContinueWithTheSingleInputVideo() {
        var editId = UUID.randomUUID();
        var continueId = UUID.randomUUID();
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(assets.findOwned(editId, identity())).thenReturn(Mono.just(
                asset(editId, "video", "storage-edit", "video/mp4", "edit.mp4")));
        when(assets.findOwned(continueId, identity())).thenReturn(Mono.just(
                asset(continueId, "video", "storage-continue", "video/mp4", "continue.mp4")));
        when(storageTransfer.providerSourceUrl(eq("storage-edit"), any(StorageSourceOptions.class)))
                .thenReturn(Mono.just(new StorageSource(
                        URI.create("https://cdn.example/edit.mp4"), null, false)));
        when(storageTransfer.providerSourceUrl(eq("storage-continue"), any(StorageSourceOptions.class)))
                .thenReturn(Mono.just(new StorageSource(
                        URI.create("https://cdn.example/continue.mp4"), null, false)));
        when(gateway.videoGeneration(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiVideoTaskSubmitted("task-edit")))
                .thenReturn(Mono.just(new AiVideoTaskSubmitted("task-continue")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.EDIT,
                        List.of(editId.toString()),
                        Map.of())))
                .assertNext(submission -> assertThat(submission.providerTaskId())
                        .isEqualTo("task-edit"))
                .verifyComplete();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.CONTINUE,
                        List.of(continueId.toString()),
                        Map.of())))
                .assertNext(submission -> assertThat(submission.providerTaskId())
                        .isEqualTo("task-continue"))
                .verifyComplete();

        var body = ArgumentCaptor.forClass(AiVideoGenerationRequest.class);
        verify(gateway, org.mockito.Mockito.times(2))
                .videoGeneration(eq(channel), eq(CREDENTIALS), body.capture());
        assertThat(body.getAllValues()).allSatisfy(value -> {
            assertThat(value.content()).extracting(AiVideoContent::type)
                    .containsExactly("text", "video_url");
            assertThat(value.content().get(1).role()).isEqualTo("reference_video");
        });
        assertThat(body.getAllValues())
                .extracting(value -> value.content().get(1).videoUrl().url())
                .containsExactly(
                        "https://cdn.example/edit.mp4",
                        "https://cdn.example/continue.mp4");
    }

    @Test
    void submitsVideoEditWithReferenceImageAndAudio() {
        var videoId = UUID.randomUUID();
        var imageId = UUID.randomUUID();
        var audioId = UUID.randomUUID();
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(assets.findOwned(videoId, identity())).thenReturn(Mono.just(
                asset(videoId, "video", "storage-edit-video", "video/mp4", "edit.mp4")));
        when(assets.findOwned(imageId, identity())).thenReturn(Mono.just(
                asset(imageId, "image", "storage-edit-image", "image/png", "reference.png")));
        when(assets.findOwned(audioId, identity())).thenReturn(Mono.just(
                asset(audioId, "audio", "storage-edit-audio", "audio/mpeg", "reference.mp3")));
        when(storageTransfer.readBytes("storage-edit-image", 100 * 1024 * 1024))
                .thenReturn(Mono.just("edit-image".getBytes(StandardCharsets.UTF_8)));
        when(storageTransfer.providerSourceUrl(
                        eq("storage-edit-video"), any(StorageSourceOptions.class)))
                .thenReturn(Mono.just(new StorageSource(
                        URI.create("https://cdn.example/edit.mp4"), null, false)));
        when(storageTransfer.providerSourceUrl(
                        eq("storage-edit-audio"), any(StorageSourceOptions.class)))
                .thenReturn(Mono.just(new StorageSource(
                        URI.create("https://cdn.example/reference.mp3"), null, false)));
        when(gateway.videoGeneration(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiVideoTaskSubmitted("task-edit-reference")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.EDIT,
                        List.of(videoId.toString(), imageId.toString(), audioId.toString()),
                        Map.of())))
                .assertNext(submission -> assertThat(submission.providerTaskId())
                        .isEqualTo("task-edit-reference"))
                .verifyComplete();

        var body = ArgumentCaptor.forClass(AiVideoGenerationRequest.class);
        verify(gateway).videoGeneration(eq(channel), eq(CREDENTIALS), body.capture());
        var content = body.getValue().content();
        assertThat(content).extracting(AiVideoContent::type)
                .containsExactly("text", "video_url", "image_url", "audio_url");
        assertThat(content.get(1).role()).isEqualTo("reference_video");
        assertThat(content.get(1).videoUrl().url()).isEqualTo("https://cdn.example/edit.mp4");
        assertThat(content.get(2).role()).isEqualTo("reference_image");
        assertThat(content.get(2).imageUrl().url()).startsWith("data:image/png;base64,");
        assertThat(content.get(3).role()).isEqualTo("reference_audio");
        assertThat(content.get(3).audioUrl().url()).isEqualTo("https://cdn.example/reference.mp3");
    }

    @Test
    void rejectsVideoEditWithoutExactlyOneInputVideo() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.EDIT,
                        List.of(),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error,
                        "generation-reference-count-invalid",
                        "仅需要一段输入视频"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.CONTINUE,
                        List.of(UUID.randomUUID().toString(), UUID.randomUUID().toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error,
                        "generation-reference-count-invalid",
                        "仅需要一段输入视频"))
                .verify();

        verifyNoInteractions(gateway);
    }

    @Test
    void rejectsVideoEditWithANonVideoInput() throws Exception {
        var assetId = UUID.randomUUID();
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(assets.findOwned(assetId, identity())).thenReturn(Mono.just(
                asset(assetId, "image", "storage-image", "image/png", "frame.png")));
        when(storageTransfer.readBytes("storage-image", 100 * 1024 * 1024))
                .thenReturn(Mono.just(png(216, 384)));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.EDIT,
                        List.of(assetId.toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error, "generation-reference-count-invalid", "一段输入视频"))
                .verify();

        verifyNoInteractions(gateway);
    }

    @Test
    void submitsVideoMotionWithOneImageAndOneVideo() {
        var imageId = UUID.randomUUID();
        var videoId = UUID.randomUUID();
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(assets.findOwned(imageId, identity())).thenReturn(Mono.just(
                asset(imageId, "image", "storage-image", "image/png", "frame.png")));
        when(assets.findOwned(videoId, identity())).thenReturn(Mono.just(
                asset(videoId, "video", "storage-video", "video/mp4", "clip.mp4")));
        when(storageTransfer.readBytes("storage-image", 100 * 1024 * 1024))
                .thenReturn(Mono.just("motion-image".getBytes(StandardCharsets.UTF_8)));
        when(storageTransfer.providerSourceUrl(eq("storage-video"), any(StorageSourceOptions.class)))
                .thenReturn(Mono.just(new StorageSource(
                        URI.create("https://cdn.example/clip.mp4"), null, false)));
        when(gateway.videoGeneration(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiVideoTaskSubmitted("task-motion")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.MOTION,
                        List.of(imageId.toString(), videoId.toString()),
                        Map.of())))
                .assertNext(submission -> assertThat(submission.providerTaskId())
                        .isEqualTo("task-motion"))
                .verifyComplete();

        var body = ArgumentCaptor.forClass(AiVideoGenerationRequest.class);
        verify(gateway).videoGeneration(eq(channel), eq(CREDENTIALS), body.capture());
        assertThat(body.getValue().content()).extracting(AiVideoContent::type)
                .containsExactly("text", "image_url", "video_url");
        assertThat(body.getValue().content().get(1).role()).isEqualTo("reference_image");
        assertThat(body.getValue().content().get(2).role()).isEqualTo("reference_video");
        assertThat(body.getValue().content().get(2).videoUrl().url())
                .isEqualTo("https://cdn.example/clip.mp4");
    }

    @Test
    void rejectsVideoMotionWithoutOneImageAndOneVideo() {
        var firstImageId = UUID.randomUUID();
        var secondImageId = UUID.randomUUID();
        var audioId = UUID.randomUUID();
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(assets.findOwned(firstImageId, identity())).thenReturn(Mono.just(
                asset(firstImageId, "image", "storage-image-1", "image/png", "first.png")));
        when(assets.findOwned(secondImageId, identity())).thenReturn(Mono.just(
                asset(secondImageId, "image", "storage-image-2", "image/png", "second.png")));
        when(assets.findOwned(audioId, identity())).thenReturn(Mono.just(
                asset(audioId, "audio", "storage-audio", "audio/mpeg", "voice.mp3")));
        when(storageTransfer.readBytes("storage-image-1", 100 * 1024 * 1024))
                .thenReturn(Mono.just(new byte[] {1}));
        when(storageTransfer.readBytes("storage-image-2", 100 * 1024 * 1024))
                .thenReturn(Mono.just(new byte[] {2}));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.MOTION,
                        List.of(firstImageId.toString(), secondImageId.toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error, "generation-reference-count-invalid", "一张输入图片和一段输入视频"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.MOTION,
                        List.of(firstImageId.toString(), audioId.toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error, "generation-input-asset-invalid", "仅支持图片与视频输入"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.MOTION,
                        List.of(firstImageId.toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error, "generation-reference-count-invalid", "一张输入图片和一段输入视频"))
                .verify();

        verifyNoInteractions(gateway);
    }

    @Test
    void rejectsReferenceMediaOutsideThePerKindLimits() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        var videoIds = IntStream.range(0, 4)
                .mapToObj(index -> UUID.randomUUID())
                .toList();
        for (var index = 0; index < videoIds.size(); index++) {
            var assetId = videoIds.get(index);
            var storageFileId = "storage-video-" + index;
            when(assets.findOwned(assetId, identity())).thenReturn(Mono.just(
                    asset(assetId, "video", storageFileId, "video/mp4", "clip-" + index + ".mp4")));
            when(storageTransfer.providerSourceUrl(eq(storageFileId), any(StorageSourceOptions.class)))
                    .thenReturn(Mono.just(new StorageSource(
                            URI.create("https://cdn.example/clip-" + index + ".mp4"), null, false)));
        }
        var audioIds = IntStream.range(0, 4)
                .mapToObj(index -> UUID.randomUUID())
                .toList();
        for (var index = 0; index < audioIds.size(); index++) {
            var assetId = audioIds.get(index);
            var storageFileId = "storage-audio-" + index;
            when(assets.findOwned(assetId, identity())).thenReturn(Mono.just(
                    asset(assetId, "audio", storageFileId, "audio/mpeg", "voice-" + index + ".mp3")));
            when(storageTransfer.providerSourceUrl(eq(storageFileId), any(StorageSourceOptions.class)))
                    .thenReturn(Mono.just(new StorageSource(
                            URI.create("https://cdn.example/voice-" + index + ".mp3"), null, false)));
        }

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.REFERENCE,
                        ids(videoIds),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error, "generation-reference-count-invalid", "参考视频数量不能超过 3 段"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.REFERENCE,
                        ids(audioIds),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error, "generation-reference-count-invalid", "参考音频数量不能超过 3 段"))
                .verify();

        verifyNoInteractions(gateway);
    }

    @Test
    void rejectsTextVideoWithInputAssets() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.TEXT,
                        List.of(UUID.randomUUID().toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error, "generation-text-input-unsupported", "纯文本生成不能携带输入素材"))
                .verify();

        verifyNoInteractions(gateway);
    }

    @Test
    void submitsVideoFramesWithFirstAndLastRoles() {
        var firstId = UUID.randomUUID();
        var lastId = UUID.randomUUID();
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(assets.findOwned(firstId, identity())).thenReturn(Mono.just(
                asset(firstId, "image", "storage-first", "image/png", "first.png")));
        when(assets.findOwned(lastId, identity())).thenReturn(Mono.just(
                asset(lastId, "image", "storage-last", "image/jpeg", "last.jpg")));
        when(storageTransfer.readBytes("storage-first", 100 * 1024 * 1024))
                .thenReturn(Mono.just("first-frame".getBytes(StandardCharsets.UTF_8)));
        when(storageTransfer.readBytes("storage-last", 100 * 1024 * 1024))
                .thenReturn(Mono.just("last-frame".getBytes(StandardCharsets.UTF_8)));
        when(gateway.videoGeneration(eq(channel), eq(CREDENTIALS), any()))
                .thenReturn(Mono.just(new AiVideoTaskSubmitted("task-first")))
                .thenReturn(Mono.just(new AiVideoTaskSubmitted("task-last")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.FRAME,
                        List.of(firstId.toString()),
                        Map.of())))
                .assertNext(submission -> assertThat(submission.providerTaskId())
                        .isEqualTo("task-first"))
                .verifyComplete();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.FRAME,
                        List.of(firstId.toString(), lastId.toString()),
                        Map.of())))
                .assertNext(submission -> assertThat(submission.providerTaskId())
                        .isEqualTo("task-last"))
                .verifyComplete();

        var body = ArgumentCaptor.forClass(AiVideoGenerationRequest.class);
        verify(gateway, org.mockito.Mockito.times(2))
                .videoGeneration(eq(channel), eq(CREDENTIALS), body.capture());
        assertThat(body.getAllValues())
                .extracting(AiVideoGenerationRequest::ratio)
                .containsOnly("adaptive");
        assertThat(body.getAllValues().get(0).content()).extracting(AiVideoContent::role)
                .containsExactly(null, "first_frame");
        assertThat(body.getAllValues().get(1).content()).extracting(AiVideoContent::role)
                .containsExactly(null, "first_frame", "last_frame");
    }

    @Test
    void rejectsVideoFramesOutsideOneOrTwoImages() {
        var videoId = UUID.randomUUID();
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(assets.findOwned(videoId, identity())).thenReturn(Mono.just(
                asset(videoId, "video", "storage-video", "video/mp4", "clip.mp4")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.FRAME,
                        List.of(videoId.toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error, "generation-input-asset-invalid", "只支持图片输入"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.FRAME,
                        List.of(
                                UUID.randomUUID().toString(),
                                UUID.randomUUID().toString(),
                                UUID.randomUUID().toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error, "generation-frame-inputs-invalid", "一到两张输入图片"))
                .verify();

        verifyNoInteractions(gateway);
    }

    @Test
    void rejectsReferenceMediaWithoutAProviderAccessibleSource() {
        var videoId = UUID.randomUUID();
        var audioId = UUID.randomUUID();
        var inlineId = UUID.randomUUID();
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(assets.findOwned(videoId, identity())).thenReturn(Mono.just(
                asset(videoId, "video", "storage-video", "video/mp4", "clip.mp4")));
        when(assets.findOwned(audioId, identity())).thenReturn(Mono.just(
                asset(audioId, "audio", "storage-audio", "audio/mpeg", "voice.mp3")));
        when(assets.findOwned(inlineId, identity())).thenReturn(Mono.just(
                asset(inlineId, "video", "storage-inline", "video/mp4", "inline.mp4")));
        when(storageTransfer.providerSourceUrl(eq("storage-video"), any(StorageSourceOptions.class)))
                .thenReturn(Mono.empty());
        when(storageTransfer.providerSourceUrl(eq("storage-audio"), any(StorageSourceOptions.class)))
                .thenReturn(Mono.empty());
        when(storageTransfer.providerSourceUrl(eq("storage-inline"), any(StorageSourceOptions.class)))
                .thenReturn(Mono.just(new StorageSource(
                        URI.create("data:video/mp4;base64,AAAA"), null, false)));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.REFERENCE,
                        List.of(videoId.toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error,
                        MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_CODE,
                        "官方服务可访问的地址"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.REFERENCE,
                        List.of(audioId.toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error,
                        MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_CODE,
                        "官方服务可访问的地址"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.REFERENCE,
                        List.of(inlineId.toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error,
                        MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_CODE,
                        "官方服务可访问的地址"))
                .verify();

        verifyNoInteractions(gateway);
    }

    @Test
    void rejectsReferenceMediaWithoutAStorageFileBeforeCallingTheProvider() {
        var videoId = UUID.randomUUID();
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(assets.findOwned(videoId, identity())).thenReturn(Mono.just(
                asset(videoId, "video", null, "video/mp4", "clip.mp4")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.REFERENCE,
                        List.of(videoId.toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error,
                        MediaGenerationGateway.INPUT_ASSET_URL_UNAVAILABLE_CODE,
                        "输入素材无法生成官方服务可访问的地址"))
                .verify();

        verifyNoInteractions(gateway, storageTransfer);
    }

    @Test
    void rejectsUnsupportedInputAssetKindsAndFormats() {
        var documentId = UUID.randomUUID();
        var videoId = UUID.randomUUID();
        var imageId = UUID.randomUUID();
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(assets.findOwned(documentId, identity())).thenReturn(Mono.just(
                asset(documentId, "document", "storage-document", "application/pdf", "doc.pdf")));
        when(assets.findOwned(videoId, identity())).thenReturn(Mono.just(
                asset(videoId, "video", "storage-video", "text/plain", "clip.mp4")));
        when(assets.findOwned(imageId, identity())).thenReturn(Mono.just(
                asset(imageId, "image", "storage-image", "image/gif", "frame.gif")));

        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.REFERENCE,
                        List.of(documentId.toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error, "generation-input-asset-invalid", "仅支持图片、视频或音频"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.REFERENCE,
                        List.of(videoId.toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error, "generation-input-asset-invalid", "输入视频格式不受支持"))
                .verify();
        StepVerifier.create(mediaGateway.submit(request(
                        GenerationTask.MediaType.VIDEO,
                        GenerationTask.Operation.REFERENCE,
                        List.of(imageId.toString()),
                        Map.of())))
                .expectErrorSatisfies(error -> assertFailure(
                        error, "generation-input-asset-invalid", "输入图片格式不受支持"))
                .verify();

        verifyNoInteractions(gateway);
    }

    @Test
    void findsTheVideoTaskAndDownloadsTheGeneratedFile() {
        var videoBytes = "video-bytes".getBytes(StandardCharsets.UTF_8);
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(gateway.videoTask(channel, CREDENTIALS, "task-1"))
                .thenReturn(Mono.just(new AiVideoGenerationTask(
                        "task-1",
                        "MiniMax-H3",
                        "succeeded",
                        null,
                        1L,
                        2L,
                        new AiVideoTaskContent("https://cdn.example/video.mp4", "prompt"),
                        "768P",
                        5,
                        Map.of(),
                        "16:9",
                        "generation",
                        "video")));
        when(http.getBinaryStream(eq(URI.create("https://cdn.example/video.mp4")), any(Duration.class)))
                .thenReturn(Flux.just(buffer(videoBytes)));

        StepVerifier.create(mediaGateway.find(new MediaGenerationGateway.Reference(
                        "client-1",
                        "task-1",
                        null,
                        CHANNEL_ID,
                        MODEL_ID,
                        "MiniMax-H3",
                        GenerationTask.MediaType.VIDEO)))
                .assertNext(state -> {
                    assertThat(state.phase()).isEqualTo(MediaGenerationGateway.Phase.SUCCEEDED);
                    assertThat(state.result().assets()).hasSize(1);
                    assertThat(readBytes(state.result().assets().getFirst().body())).isEqualTo(videoBytes);
                })
                .verifyComplete();
    }

    @Test
    void mapsVideoFailureToAStableError() {
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
        when(secrets.resolve(channel)).thenReturn(Mono.just(CREDENTIALS));
        when(gateway.videoTask(channel, CREDENTIALS, "task-2"))
                .thenReturn(Mono.just(new AiVideoGenerationTask(
                        "task-2",
                        "MiniMax-H3",
                        "failed",
                        new cn.tolim.pudans.contract.ai.dto.AiVideoError("1001", "生成失败"),
                        null,
                        null,
                        null,
                        null,
                        null,
                        Map.of(),
                        null,
                        null,
                        null)));

        StepVerifier.create(mediaGateway.find(new MediaGenerationGateway.Reference(
                        "client-2",
                        "task-2",
                        null,
                        CHANNEL_ID,
                        MODEL_ID,
                        "MiniMax-H3",
                        GenerationTask.MediaType.VIDEO)))
                .assertNext(state -> {
                    assertThat(state.phase()).isEqualTo(MediaGenerationGateway.Phase.FAILED);
                    assertThat(state.errorCode()).isEqualTo("1001");
                    assertThat(state.errorMessage()).isEqualTo("生成失败");
                })
                .verifyComplete();
    }

    private static MediaGenerationGateway.Request request(
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation,
            List<String> inputAssetIds,
            Map<String, Object> settings) {
        return request("MiniMax-H3", mediaType, operation, inputAssetIds, settings);
    }

    private static MediaGenerationGateway.Request request(
            String providerModel,
            GenerationTask.MediaType mediaType,
            GenerationTask.Operation operation,
            List<String> inputAssetIds,
            Map<String, Object> settings) {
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
                null);
    }

    private static RequestIdentity identity() {
        return new RequestIdentity(OWNER_ID.toString(), "workspace-1");
    }

    private static List<String> ids(List<UUID> values) {
        return values.stream().map(UUID::toString).toList();
    }

    private static void assertFailure(Throwable error, String code, String message) {
        assertThat(error)
                .isInstanceOfSatisfying(MediaGenerationGateway.Failure.class, failure -> {
                    assertThat(failure.code()).isEqualTo(code);
                    assertThat(failure.getMessage()).contains(message);
                });
    }

    private static Asset asset(UUID id, String storageFileId, String contentType) {
        return asset(id, "image", storageFileId, contentType, "input.jpg");
    }

    private static Asset asset(
            UUID id, String kind, String storageFileId, String contentType, String name) {
        return new Asset(
                id,
                OWNER_ID.toString(),
                "workspace-1",
                kind,
                "creation",
                storageFileId,
                null,
                null,
                name,
                null,
                null,
                Map.of(),
                contentType,
                10L,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                "active",
                null,
                null);
    }

    private static DataBuffer buffer(byte[] bytes) {
        return DefaultDataBufferFactory.sharedInstance.wrap(bytes);
    }

    private static byte[] png(int width, int height) throws Exception {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        try (var output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        }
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
