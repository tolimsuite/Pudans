package cn.tolim.pudans.core.creation.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

import cn.tolim.pudans.contract.ai.AiChannelModel;
import cn.tolim.pudans.contract.ai.AiModel;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.ai.AiChannelEntity;
import cn.tolim.pudans.infra.r2dbc.ai.AiChannelModelRepository;
import cn.tolim.pudans.infra.r2dbc.ai.AiChannelRepository;
import cn.tolim.pudans.infra.r2dbc.ai.AiModelRepository;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class AiGenerationModelCatalogTest {

    private static final UUID CHANNEL_ID = UUID.randomUUID();

    private static final Map<String, Object> VIDEO_SCHEMA = Map.of(
            "mediaTypes",
            Map.of(
                    "video",
                    Map.of(
                            "supportedModes",
                            List.of("text", "frame"),
                            "defaults",
                            Map.of("resolution", "480P", "duration", 4, "ratio", "16:9"),
                            "parameters",
                            Map.of(
                                    "resolution",
                                    Map.of("type", "enum", "enum", List.of("480P", "720P")),
                                    "duration",
                                    Map.of("type", "integer", "min", 4, "max", 15),
                                    "ratio",
                                    Map.of("type", "enum", "enum", List.of("16:9", "9:16")),
                                    "n",
                                    Map.of("type", "integer", "min", 1, "max", 9)))));

    private static final Map<String, Object> TEXT_ONLY_SCHEMA = Map.of(
            "mediaTypes",
            Map.of(
                    "video",
                    Map.of(
                            "supportedModes",
                            List.of("text"),
                            "parameters",
                            Map.of("duration", Map.of("type", "integer", "min", 4, "max", 15)))));

    private static final Map<String, Object> AUDIO_SCHEMA = Map.of(
            "mediaTypes",
            Map.of(
                    "audio",
                    Map.of(
                            "supportedModes",
                            List.of("speech"),
                            "parameters",
                            Map.of(
                                    "format",
                                    Map.of("type", "enum", "enum", List.of("mp3", "wav")),
                                    "voice",
                                    Map.of("type", "enum", "enum", List.of("Cherry", "Ethan")),
                                    "sampleRate",
                                    Map.of("type", "integer", "min", 8000, "max", 48000),
                                    "speed",
                                    Map.of("type", "number", "min", 0.5, "max", 2.0)))));

    private static final Map<String, Object> REFERENCE_SCHEMA = Map.of(
            "mediaTypes",
            Map.of(
                    "video",
                    Map.of(
                            "supportedModes",
                            List.of("reference"),
                            "defaults",
                            Map.of("resolution", "480P", "duration", 4, "ratio", "16:9"),
                            "limits",
                            Map.of("referenceCount", Map.of("min", 1, "max", 16)),
                            "parameters",
                            Map.of(
                                    "resolution",
                                    Map.of("type", "enum", "enum", List.of("480P", "720P")),
                                    "duration",
                                    Map.of("type", "integer", "min", 4, "max", 15),
                                    "ratio",
                                    Map.of("type", "enum", "enum", List.of("16:9", "9:16"))))));

    @Mock
    AiModelRepository models;

    @Mock
    AiChannelModelRepository channelModels;

    @Mock
    AiChannelRepository channels;

    private AiGenerationModelCatalog catalog;

    @BeforeEach
    void setUp() {
        catalog = new AiGenerationModelCatalog(models, channelModels, channels);
    }

    @Test
    void exposesOnlyModesDeclaredByTheModelSchema() {
        var model = model("minimax/MiniMax-H3", Map.of("video", Map.of()), VIDEO_SCHEMA);
        stubRoute(model);

        StepVerifier.create(catalog.resolve(model.id()))
                .assertNext(profile -> {
                    assertThat(profile.mediaTypes()).containsExactly(GenerationTask.MediaType.VIDEO);
                    assertThat(profile.supportedModes())
                            .containsExactlyInAnyOrder(
                                    GenerationTask.Operation.TEXT,
                                    GenerationTask.Operation.FRAME);
                    assertThat(profile.parameterSchema()).isEqualTo(VIDEO_SCHEMA);
                    assertThat(profile.maxConcurrency()).isEqualTo(30);
                    assertThat(profile.rateLimit()).isEqualTo(300);
                    assertThat(profile.timeoutMs()).isEqualTo(45000);
                })
                .verifyComplete();
    }

    @Test
    void exposesDeclaredCatalogMetadataOnTheProfile() {
        var capabilities = Map.<String, Object>of(
                "video",
                Map.of(
                        "source",
                        "provider-discovery",
                        "catalog",
                        Map.of(
                                "provider", "minimax",
                                "source", "provider-catalog",
                                "adaptationStatus", "AVAILABLE",
                                "enabled", true)));
        var model = model("minimax/MiniMax-H3", capabilities, VIDEO_SCHEMA);
        stubRoute(model);

        StepVerifier.create(catalog.resolve(model.id()))
                .assertNext(profile -> {
                    assertThat(profile.displayName()).isEqualTo("minimax/MiniMax-H3");
                    assertThat(profile.adaptationStatus()).isEqualTo("AVAILABLE");
                    assertThat(profile.enabled()).isTrue();
                    assertThat(profile.source()).isEqualTo("provider-catalog");
                    assertThat(profile.verifiedAt()).isNull();
                })
                .verifyComplete();
    }

    @Test
    void doesNotResolveDisabledModelsBeforeLoadingTheRoute() {
        var model = model("minimax/MiniMax-H3", Map.of("video", Map.of()), VIDEO_SCHEMA, "disabled");
        when(models.findById(model.id())).thenReturn(Mono.just(model));

        StepVerifier.create(catalog.resolve(model.id())).verifyComplete();

        verifyNoInteractions(channelModels, channels);
    }

    @Test
    void doesNotResolveRetiredModelsWhoseDatabaseStatusIsActive() {
        var model = model(
                "MiniMax-Hailuo-2.3",
                Map.of("video", Map.of("catalog", Map.of("retired", true))),
                VIDEO_SCHEMA);
        when(models.findById(model.id())).thenReturn(Mono.just(model));

        StepVerifier.create(catalog.resolve(model.id())).verifyComplete();

        verifyNoInteractions(channelModels, channels);
    }

    @Test
    void doesNotResolvePlaceholderModelsWhoseDatabaseStatusIsActive() {
        var model = model(
                "deepseek-v4-pro",
                Map.of(
                        "video",
                        Map.of(
                                "catalog",
                                Map.of(
                                        "adaptationStatus", "PLACEHOLDER",
                                        "enabled", false))),
                VIDEO_SCHEMA);
        when(models.findById(model.id())).thenReturn(Mono.just(model));

        StepVerifier.create(catalog.resolve(model.id())).verifyComplete();

        verifyNoInteractions(channelModels, channels);
    }

    @Test
    void doesNotResolveModelsDisabledByCatalogMetadata() {
        var model = model(
                "minimax/MiniMax-H3",
                Map.of("video", Map.of("catalog", Map.of("enabled", false))),
                VIDEO_SCHEMA);
        when(models.findById(model.id())).thenReturn(Mono.just(model));

        StepVerifier.create(catalog.resolve(model.id())).verifyComplete();

        verifyNoInteractions(channelModels, channels);
    }

    @Test
    void exposesEveryDeclaredCreationMode() {
        var schema = Map.<String, Object>of(
                "mediaTypes",
                Map.of(
                        "image",
                        Map.of(
                                "supportedModes",
                                List.of(
                                        "text",
                                        "reference",
                                        "frame",
                                        "edit",
                                        "motion",
                                        "continue"),
                                "parameters",
                                Map.of(
                                        "duration",
                                        Map.of("type", "integer", "min", 1, "max", 2)))));
        var model = model("test-image", Map.of("image", Map.of()), schema);
        stubRoute(model);

        StepVerifier.create(catalog.resolve(model.id()))
                .assertNext(profile -> assertThat(profile.supportedModes())
                        .containsExactlyInAnyOrder(
                                GenerationTask.Operation.TEXT,
                                GenerationTask.Operation.REFERENCE,
                                GenerationTask.Operation.FRAME,
                                GenerationTask.Operation.EDIT,
                                GenerationTask.Operation.MOTION,
                                GenerationTask.Operation.CONTINUE))
                .verifyComplete();
    }

    @Test
    void exposesOnlyModesForTheResolvedMediaType() {
        var schema = Map.<String, Object>of(
                "mediaTypes",
                Map.of(
                        "image",
                        Map.of("supportedModes", List.of("text", "edit")),
                        "video",
                        Map.of("supportedModes", List.of("text", "frame"))));
        var model = model(
                "test-multimedia",
                Map.of("image", Map.of(), "video", Map.of()),
                schema);
        stubRoute(model);

        StepVerifier.create(catalog.resolve(model.id(), GenerationTask.MediaType.IMAGE))
                .assertNext(profile -> {
                    assertThat(profile.mediaTypes())
                            .containsExactly(GenerationTask.MediaType.IMAGE);
                    assertThat(profile.supportedModes())
                            .containsExactlyInAnyOrder(
                                    GenerationTask.Operation.TEXT,
                                    GenerationTask.Operation.EDIT)
                            .doesNotContain(GenerationTask.Operation.FRAME);
                })
                .verifyComplete();
        StepVerifier.create(catalog.resolve(model.id(), GenerationTask.MediaType.VIDEO))
                .assertNext(profile -> {
                    assertThat(profile.mediaTypes())
                            .containsExactly(GenerationTask.MediaType.VIDEO);
                    assertThat(profile.supportedModes())
                            .containsExactlyInAnyOrder(
                                    GenerationTask.Operation.TEXT,
                                    GenerationTask.Operation.FRAME)
                            .doesNotContain(GenerationTask.Operation.EDIT);
                })
                .verifyComplete();
    }

    @Test
    void keepsTheFullModeUnionForCatalogResolution() {
        var schema = Map.<String, Object>of(
                "mediaTypes",
                Map.of(
                        "image",
                        Map.of("supportedModes", List.of("text", "edit")),
                        "video",
                        Map.of("supportedModes", List.of("text", "frame"))));
        var model = model(
                "test-multimedia",
                Map.of("image", Map.of(), "video", Map.of()),
                schema);
        stubRoute(model);

        StepVerifier.create(catalog.resolve(model.id()))
                .assertNext(profile -> {
                    assertThat(profile.mediaTypes())
                            .containsExactlyInAnyOrder(
                                    GenerationTask.MediaType.IMAGE,
                                    GenerationTask.MediaType.VIDEO);
                    assertThat(profile.supportedModes())
                            .containsExactlyInAnyOrder(
                                    GenerationTask.Operation.TEXT,
                                    GenerationTask.Operation.EDIT,
                                    GenerationTask.Operation.FRAME);
                })
                .verifyComplete();
    }

    @Test
    void rejectsAMediaTypeOutsideTheResolvedModel() {
        var model = model("test-image", Map.of("image", Map.of()), Map.of());
        when(models.findById(model.id())).thenReturn(Mono.just(model));

        StepVerifier.create(catalog.resolve(model.id(), GenerationTask.MediaType.VIDEO))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(ApiException.class);
                    assertThat(((ApiException) error).getCode())
                            .isEqualTo("generation-model-media-type-unsupported");
                })
                .verify();
        verifyNoInteractions(channelModels, channels);
    }

    @Test
    void doesNotInferModesFromMediaCapabilities() {
        var model = model("minimax/MiniMax-H3", Map.of("video", Map.of()), Map.of());
        stubRoute(model);

        StepVerifier.create(catalog.resolve(model.id()))
                .assertNext(profile -> assertThat(profile.supportedModes()).isEmpty())
                .verifyComplete();
    }

    @Test
    void doesNotTreatOperationsAsSupportedModes() {
        var schema = Map.<String, Object>of(
                "operations",
                List.of("frame"),
                "mediaTypes",
                Map.of("video", Map.of("operations", List.of("text"))));
        var model = model("minimax/MiniMax-H3", Map.of("video", Map.of()), schema);
        stubRoute(model);

        StepVerifier.create(catalog.resolve(model.id()))
                .assertNext(profile -> assertThat(profile.supportedModes()).isEmpty())
                .verifyComplete();
    }

    @Test
    void readsParameterSchemaWithoutRequiringAnEnabledRoute() {
        var schema = Map.<String, Object>of(
                "mediaTypes",
                Map.of("video", Map.of("supportedModes", List.of("text"))));
        var model = new AiModel(
                UUID.randomUUID(),
                "minimax/MiniMax-H3",
                "MiniMax-H3",
                null,
                Map.of("video", Map.of()),
                null,
                null,
                schema,
                "disabled",
                Instant.now(),
                Instant.now());
        when(models.findById(model.id())).thenReturn(Mono.just(model));

        StepVerifier.create(catalog.parameterSchema(model.id()))
                .assertNext(result -> assertThat(result).isEqualTo(schema))
                .verifyComplete();

        verifyNoInteractions(channelModels, channels);
    }

    @Test
    void returnsNoParameterSchemaWhenTheModelDoesNotExist() {
        var modelId = UUID.randomUUID();
        when(models.findById(modelId)).thenReturn(Mono.empty());

        StepVerifier.create(catalog.parameterSchema(modelId)).verifyComplete();
    }

    @Test
    void returnsAnEmptyParameterSchemaWhenTheModelDeclaresNone() {
        var model = model("minimax/MiniMax-H3", Map.of("video", Map.of()), Map.of());
        when(models.findById(model.id())).thenReturn(Mono.just(model));

        StepVerifier.create(catalog.parameterSchema(model.id()))
                .assertNext(result -> assertThat(result).isEmpty())
                .verifyComplete();
    }

    @Test
    void rejectsModeThatTheModelDoesNotDeclare() {
        var profile = new GenerationModelProfile(
                UUID.randomUUID(),
                "minimax",
                "MiniMax-H3",
                CHANNEL_ID,
                Set.of(GenerationTask.MediaType.VIDEO),
                Set.of(GenerationTask.Operation.TEXT),
                TEXT_ONLY_SCHEMA);

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.FRAME,
                                "prompt",
                                Map.of(),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-model-mode-unsupported");
    }

    @Test
    void rejectsMediaTypeOutsideTheModelProfile() {
        var profile = profile(Set.of(GenerationTask.Operation.TEXT));

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.AUDIO,
                                GenerationTask.Operation.TEXT,
                                "prompt",
                                Map.of(),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-model-media-type-unsupported");
    }

    @Test
    void fillsOnlyDeclaredDefaults() {
        var profile = profile(Set.of(GenerationTask.Operation.TEXT));

        var normalized = catalog.normalize(
                profile,
                GenerationTask.MediaType.VIDEO,
                Map.of("duration", 10, "seed", 7));

        assertThat(normalized)
                .containsEntry("resolution", "480P")
                .containsEntry("ratio", "16:9")
                .containsEntry("duration", 10)
                .containsEntry("seed", 7);
    }

    @Test
    void fillsParameterLevelDefaultsWhenNoDefaultsMapIsPresent() {
        var schema = Map.<String, Object>of(
                "mediaTypes",
                Map.of(
                        "image",
                        Map.of(
                                "supportedModes",
                                List.of("text"),
                                "parameters",
                                Map.of(
                                        "resolution",
                                        Map.of(
                                                "type",
                                                "enum",
                                                "enum",
                                                List.of("480P", "720P"),
                                                "default",
                                                "480P"),
                                        "ratio",
                                        Map.of(
                                                "type",
                                                "enum",
                                                "enum",
                                                List.of("1:1", "16:9"),
                                                "default",
                                                "1:1")))));
        var profile = new GenerationModelProfile(
                UUID.randomUUID(),
                "minimax",
                "image-01",
                CHANNEL_ID,
                Set.of(GenerationTask.MediaType.IMAGE),
                Set.of(GenerationTask.Operation.TEXT),
                schema);

        var normalized = catalog.normalize(
                profile, GenerationTask.MediaType.IMAGE, Map.of());

        assertThat(normalized)
                .containsEntry("resolution", "480P")
                .containsEntry("ratio", "1:1");
        assertThatCode(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.IMAGE,
                                GenerationTask.Operation.TEXT,
                                "prompt",
                                Map.of(),
                                List.of())
                        .block())
                .doesNotThrowAnyException();
    }

    @Test
    void treatsNullSettingValuesAsUnset() {
        var settings = new HashMap<String, Object>();
        settings.put("resolution", null);
        settings.put("duration", null);
        var profile = profile(Set.of(GenerationTask.Operation.TEXT));

        var normalized = catalog.normalize(
                profile, GenerationTask.MediaType.VIDEO, settings);

        assertThat(normalized)
                .containsEntry("resolution", "480P")
                .containsEntry("duration", 4)
                .containsEntry("ratio", "16:9")
                .containsEntry("n", 1);
        assertThatCode(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.TEXT,
                                "prompt",
                                normalized,
                                List.of())
                        .block())
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsSettingsThatTheModelDoesNotDeclare() {
        var profile = profile(Set.of(GenerationTask.Operation.TEXT));

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.TEXT,
                                "prompt",
                                Map.of("firstFrame", "asset-1"),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-parameter-unsupported");
    }

    @Test
    void rejectsTextModeWithInputAssets() {
        var profile = profile(Set.of(GenerationTask.Operation.TEXT));

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.TEXT,
                                "prompt",
                                Map.of(),
                                List.of("asset-1"))
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-text-input-unsupported");
    }

    @Test
    void acceptsOneOrTwoFramesForFrameMode() {
        var profile = profile(Set.of(GenerationTask.Operation.FRAME));

        assertThatCode(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.FRAME,
                                "prompt",
                                Map.of(),
                                List.of("asset-1"))
                        .block())
                .doesNotThrowAnyException();
        assertThatCode(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.FRAME,
                                "prompt",
                                Map.of(),
                                List.of("asset-1", "asset-2"))
                        .block())
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.FRAME,
                                "prompt",
                                Map.of(),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-frame-inputs-invalid");
        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.FRAME,
                                "prompt",
                                Map.of(),
                                List.of("asset-1", "asset-2", "asset-3"))
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-frame-inputs-invalid");
    }

    @Test
    void enforcesReferenceCountLimitsDeclaredByTheModelSchema() {
        var schema = Map.<String, Object>of(
                "mediaTypes",
                Map.of(
                        "image",
                        Map.of(
                                "supportedModes",
                                List.of("reference"),
                                "limits",
                                Map.of("referenceCount", Map.of("min", 1, "max", 1)))));
        var profile = new GenerationModelProfile(
                UUID.randomUUID(),
                "minimax",
                "image-01",
                CHANNEL_ID,
                Set.of(GenerationTask.MediaType.IMAGE),
                Set.of(GenerationTask.Operation.REFERENCE),
                schema);

        assertThatCode(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.IMAGE,
                                GenerationTask.Operation.REFERENCE,
                                "prompt",
                                Map.of(),
                                List.of("asset-1"))
                        .block())
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.IMAGE,
                                GenerationTask.Operation.REFERENCE,
                                "prompt",
                                Map.of(),
                                List.of("asset-1", "asset-2"))
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-reference-count-invalid");
    }

    @Test
    void rejectsDurationOutsideTheDeclaredRange() {
        var profile = profile(Set.of(GenerationTask.Operation.TEXT));

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.TEXT,
                                "prompt",
                                Map.of("duration", 30),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-duration-invalid");
    }

    @Test
    void rejectsResolutionOutsideTheDeclaredEnum() {
        var profile = profile(Set.of(GenerationTask.Operation.TEXT));

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.TEXT,
                                "prompt",
                                Map.of("resolution", "4K"),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-resolution-invalid");
    }

    @Test
    void rejectsToggleThatTheModelDoesNotDeclare() {
        var profile = profile(Set.of(GenerationTask.Operation.TEXT));

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.TEXT,
                                "prompt",
                                Map.of("audio", Boolean.TRUE),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-parameter-unsupported");
    }

    @Test
    void rejectsEnumValuesOutsideAnyDeclaredOption() {
        var profile = audioProfile();

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.AUDIO,
                                GenerationTask.Operation.SPEECH,
                                "prompt",
                                Map.of("format", "flac", "voice", "Cherry"),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-parameter-invalid");
    }

    @Test
    void rejectsMissingEnumValuesInsteadOfLeavingProviderDefaults() {
        var profile = audioProfile();

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.AUDIO,
                                GenerationTask.Operation.SPEECH,
                                "prompt",
                                Map.of("format", "mp3"),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-parameter-invalid");
    }

    @Test
    void rejectsNumericValuesOutsideAnyDeclaredRange() {
        var profile = audioProfile();

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.AUDIO,
                                GenerationTask.Operation.SPEECH,
                                "prompt",
                                Map.of(
                                        "format", "mp3",
                                        "voice", "Cherry",
                                        "sampleRate", 96000),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-parameter-invalid");
    }

    @Test
    void rejectsFractionalDurationBeforeQuoting() {
        var profile = profile(Set.of(GenerationTask.Operation.TEXT));

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.TEXT,
                                "prompt",
                                Map.of("duration", 4.5),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-duration-invalid");
    }

    @Test
    void rejectsFractionalQuantityBeforeQuoting() {
        var profile = profile(Set.of(GenerationTask.Operation.TEXT));

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.TEXT,
                                "prompt",
                                Map.of("n", 1.5),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-quantity-invalid");
    }

    @Test
    void rejectsVideoModelWithoutDeclaredDuration() {
        var profile = profileWithSchema(Map.of(
                "mediaTypes",
                Map.of(
                        "video",
                        Map.of(
                                "supportedModes",
                                List.of("text"),
                                "defaults",
                                Map.of("resolution", "480P", "ratio", "16:9"),
                                "parameters",
                                Map.of(
                                        "resolution",
                                        Map.of("type", "enum", "enum", List.of("480P", "720P")),
                                        "ratio",
                                        Map.of("type", "enum", "enum", List.of("16:9", "9:16")))))));

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.TEXT,
                                "prompt",
                                Map.of(),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-duration-invalid");
    }

    @Test
    void rejectsVideoModelWithoutDeclaredResolution() {
        var profile = profileWithSchema(Map.of(
                "mediaTypes",
                Map.of(
                        "video",
                        Map.of(
                                "supportedModes",
                                List.of("text"),
                                "defaults",
                                Map.of("duration", 4, "ratio", "16:9"),
                                "parameters",
                                Map.of(
                                        "duration",
                                        Map.of("type", "integer", "min", 4, "max", 15),
                                        "ratio",
                                        Map.of("type", "enum", "enum", List.of("16:9", "9:16")))))));

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.TEXT,
                                "prompt",
                                Map.of(),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-resolution-invalid");
    }

    @Test
    void rejectsNonNumericValuesForRangeParameters() {
        var profile = audioProfile();

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.AUDIO,
                                GenerationTask.Operation.SPEECH,
                                "prompt",
                                Map.of(
                                        "format", "mp3",
                                        "voice", "Cherry",
                                        "sampleRate", "24000"),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-parameter-invalid");
    }

    @Test
    void acceptsDeclaredEnumAndNumericValuesWithinRange() {
        var profile = audioProfile();

        assertThatCode(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.AUDIO,
                                GenerationTask.Operation.SPEECH,
                                "prompt",
                                Map.of(
                                        "format", "wav",
                                        "voice", "Ethan",
                                        "sampleRate", 24000,
                                        "speed", 1.5),
                                List.of())
                        .block())
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsQuantityOutsideTheDeclaredMaximum() {
        var profile = profile(Set.of(GenerationTask.Operation.TEXT));

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.TEXT,
                                "prompt",
                                Map.of("n", 10),
                                List.of())
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-quantity-invalid");
    }

    @Test
    void acceptsSixteenInputAssetsForReferenceMode() {
        var profile = profileWithSchema(
                REFERENCE_SCHEMA, Set.of(GenerationTask.Operation.REFERENCE));
        var assets = IntStream.range(0, 16)
                .mapToObj(index -> "asset-" + index)
                .toList();

        assertThatCode(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.REFERENCE,
                                "prompt",
                                Map.of(),
                                assets)
                        .block())
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsMoreThanSixteenInputAssets() {
        var profile = profileWithSchema(
                REFERENCE_SCHEMA, Set.of(GenerationTask.Operation.REFERENCE));
        var assets = IntStream.range(0, 17)
                .mapToObj(index -> "asset-" + index)
                .toList();

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.VIDEO,
                                GenerationTask.Operation.REFERENCE,
                                "prompt",
                                Map.of(),
                                assets)
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-reference-count-invalid");
    }

    @Test
    void rejectsInputModesWithoutDeclaredReferenceBounds() {
        var schema = Map.<String, Object>of(
                "mediaTypes",
                Map.of(
                        "image",
                        Map.of("supportedModes", List.of("upscale"))));
        var profile = new GenerationModelProfile(
                UUID.randomUUID(),
                "minimax",
                "MiniMax-H3-Image",
                CHANNEL_ID,
                Set.of(GenerationTask.MediaType.IMAGE),
                Set.of(GenerationTask.Operation.UPSCALE),
                schema);

        assertThatThrownBy(() -> catalog
                        .validate(
                                profile,
                                GenerationTask.MediaType.IMAGE,
                                GenerationTask.Operation.UPSCALE,
                                "prompt",
                                Map.of(),
                                List.of("asset-1"))
                        .block())
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode())
                .isEqualTo("generation-reference-count-invalid");
    }

    private static GenerationModelProfile profile(Set<GenerationTask.Operation> modes) {
        return profileWithSchema(VIDEO_SCHEMA, modes);
    }

    private static GenerationModelProfile profileWithSchema(Map<String, Object> schema) {
        return profileWithSchema(schema, Set.of(GenerationTask.Operation.TEXT));
    }

    private static GenerationModelProfile profileWithSchema(
            Map<String, Object> schema, Set<GenerationTask.Operation> modes) {
        return new GenerationModelProfile(
                UUID.randomUUID(),
                "minimax",
                "MiniMax-H3",
                CHANNEL_ID,
                Set.of(GenerationTask.MediaType.VIDEO),
                modes,
                schema);
    }

    private static GenerationModelProfile audioProfile() {
        return new GenerationModelProfile(
                UUID.randomUUID(),
                "dashscope",
                "qwen-audio-3.1",
                CHANNEL_ID,
                Set.of(GenerationTask.MediaType.AUDIO),
                Set.of(GenerationTask.Operation.SPEECH),
                AUDIO_SCHEMA);
    }

    private void stubRoute(AiModel model) {
        var channelModel = new AiChannelModel(
                UUID.randomUUID(),
                CHANNEL_ID,
                model.id(),
                "provider-model",
                1,
                100,
                true,
                Map.of(),
                Map.of(),
                Instant.now(),
                Instant.now());
        var channel = new AiChannelEntity();
        channel.setId(CHANNEL_ID);
        channel.setProvider("minimax");
        channel.setStatus("active");
        channel.setMaxConcurrency(30);
        channel.setRateLimit(300);
        channel.setTimeoutMs(45000);
        when(models.findById(model.id())).thenReturn(Mono.just(model));
        when(channelModels.findEnabledRoute(model.id())).thenReturn(Mono.just(channelModel));
        when(channels.findById(CHANNEL_ID)).thenReturn(Mono.just(channel));
    }

    private static AiModel model(
            String logicalName, Map<String, Object> capabilities, Map<String, Object> schema) {
        return model(logicalName, capabilities, schema, "active");
    }

    private static AiModel model(
            String logicalName,
            Map<String, Object> capabilities,
            Map<String, Object> schema,
            String status) {
        return new AiModel(
                UUID.randomUUID(),
                logicalName,
                logicalName,
                null,
                capabilities,
                null,
                null,
                schema,
                status,
                Instant.now(),
                Instant.now());
    }
}
