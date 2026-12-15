package cn.tolim.pudans.core.ai.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cn.tolim.pudans.contract.ai.AiDefaultModel;
import cn.tolim.pudans.contract.ai.AiModel;
import cn.tolim.pudans.contract.ai.AiPriceRule;
import cn.tolim.pudans.contract.ai.CatalogEntry;
import cn.tolim.pudans.contract.ai.dto.AiProviderModelDescriptor;
import cn.tolim.pudans.contract.ai.dto.AiToolDescriptor;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.core.ai.provider.AiProviders;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.ai.AiDefaultModelRepository;
import cn.tolim.pudans.infra.r2dbc.ai.AiModelRepository;
import cn.tolim.pudans.infra.r2dbc.ai.AiPriceRuleRepository;
import cn.tolim.pudans.infra.r2dbc.ai.catalog.CatalogEntryRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class AiCatalogsTest {

    private static final Instant NOW = Instant.parse("2026-11-25T02:00:00Z");

    @Mock
    CatalogEntryRepository entries;

    @Mock
    AiModelRepository models;

    @Mock
    AiPriceRuleRepository priceRules;

    @Mock
    AiDefaultModelRepository defaults;

    @Mock
    ObjectProvider<AiCapabilityRegistry> registryProvider;

    @Mock
    AiCapabilities capabilities;

    @Mock
    AiProviders providers;

    private AiCatalogs catalogs;

    @BeforeEach
    void setUp() {
        catalogs = new AiCatalogs(entries, models, priceRules, defaults, registryProvider, capabilities, providers);
        catalogs.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().when(capabilities.disabledKeys()).thenReturn(Mono.just(Set.of()));
        lenient().when(providers.documentedModels()).thenReturn(List.of());
        lenient()
                .when(defaults.findByWorkspaceAndCapability("console", "chat"))
                .thenReturn(Mono.empty());
    }

    @Test
    void returnsCapabilityMatrixForAnAliasedAvailableModel() {
        var capabilities = Map.<String, Object>of(
                "video",
                Map.of(
                        "catalog",
                        Map.of(
                                "provider", "minimax",
                                "model", "MiniMax-H3-Max",
                                "enabled", true,
                                "adaptationStatus", "AVAILABLE")));
        var schema = Map.<String, Object>of(
                "mediaTypes",
                Map.of(
                        "video",
                        Map.of(
                                "supportedModes", List.of("text", "reference", "frame"),
                                "parameters",
                                        Map.of(
                                                "resolution",
                                                        Map.of(
                                                                "type", "enum",
                                                                "enum", List.of("1080P", "480P"),
                                                                "default", "1080P"),
                                                "duration",
                                                        Map.of(
                                                                "type", "integer",
                                                                "min", 2,
                                                                "max", 15,
                                                                "default", 10),
                                                "audio",
                                                        Map.of(
                                                                "type", "boolean",
                                                                "default", true)),
                                "limits",
                                        Map.of(
                                                "referenceCount",
                                                Map.of("min", 1, "max", 2)))));
        var model = model("minimax/MiniMax-H3-Max", capabilities, schema);
        when(models.findAvailable()).thenReturn(Flux.just(model));
        when(priceRules.findEffectiveModel(model.id(), NOW))
                .thenReturn(Mono.just(priceRule(model.id(), "video_second")));

        var capability = catalogs.capability("h3-max").block();

        assertThat(capability).isNotNull();
        assertThat(capability.modelId()).isEqualTo("minimax/MiniMax-H3-Max");
        assertThat(capability.mediaTypes()).containsExactly("video");
        assertThat(capability.supportedModes()).containsExactly("frame", "reference", "text");
        assertThat(capability.audioSupported()).isTrue();
        assertThat(capability.frameSupported()).isTrue();
        assertThat(capability.pricingMode()).isEqualTo("unit_credit");
        assertThat(capability.pricingUnit()).isEqualTo("video_second");
        var media = capability.media().getFirst();
        assertThat(media.durationMin()).isEqualTo(2);
        assertThat(media.durationMax()).isEqualTo(15);
        assertThat(media.resolutions()).containsExactly("1080P", "480P");
        assertThat(media.referenceMin()).isEqualTo(1);
        assertThat(media.referenceMax()).isEqualTo(2);
        assertThat(media.defaults())
                .containsEntry("resolution", "1080P")
                .containsEntry("duration", 10)
                .containsEntry("audio", true);
    }

    @Test
    void leavesPricingUnknownWhenTheEffectivePriceRuleIsMissing() {
        var model = model(
                "minimax/MiniMax-H3-Max",
                Map.of("video", Map.of()),
                Map.of(
                        "mediaTypes",
                        Map.of(
                                "video",
                                Map.of(
                                        "supportedModes", List.of("text"),
                                        "parameters",
                                                Map.of(
                                                        "resolution",
                                                                Map.of(
                                                                        "type", "enum",
                                                                        "enum", List.of("480P"),
                                                                        "default", "480P"),
                                                        "duration",
                                                                Map.of(
                                                                        "type", "integer",
                                                                        "min", 4,
                                                                        "max", 15,
                                                                        "default", 4))))));
        when(models.findAvailable()).thenReturn(Flux.just(model));
        when(priceRules.findEffectiveModel(model.id(), NOW)).thenReturn(Mono.empty());

        var capability = catalogs.capability("minimax/MiniMax-H3-Max").block();

        assertThat(capability).isNotNull();
        assertThat(capability.pricingMode()).isNull();
        assertThat(capability.pricingUnit()).isNull();
    }

    @Test
    void rejectsAnAmbiguousModelAliasBeforeReadingPrices() {
        when(models.findAvailable())
                .thenReturn(Flux.just(
                        model("minimax/shared", Map.of("image", Map.of())),
                        model("dashscope/shared", Map.of("image", Map.of()))));

        StepVerifier.create(catalogs.capability("shared"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(409);
                            assertThat(api.getCode()).isEqualTo("ai-model-reference-ambiguous");
                        }))
                .verify();

        verifyNoInteractions(priceRules);
    }

    @Test
    void rejectsUnknownBlankAndRetiredModelReferences() {
        StepVerifier.create(catalogs.capability(" "))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("ai-model-reference-required");
                        }))
                .verify();

        var retired = model(
                "minimax/retired",
                Map.of("image", Map.of("catalog", Map.of("retired", true))));
        when(models.findAvailable()).thenReturn(Flux.just(retired));

        StepVerifier.create(catalogs.capability("retired"))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(404);
                            assertThat(api.getCode()).isEqualTo("ai-model-not-found");
                        }))
                .verify();

        verifyNoInteractions(priceRules);
    }

    @Test
    void returnsEmptyCatalogsWhenNothingIsConfiguredOrRegistered() {
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        when(models.findAvailable()).thenReturn(Flux.empty());
        when(defaults.findByWorkspaceAndCapability("workspace-a", "chat")).thenReturn(Mono.empty());
        when(registryProvider.getIfAvailable()).thenReturn(null);

        var creation = catalogs.creation(GenerationTask.Operation.TEXT).block();
        var chat = catalogs.chat("workspace-a").block();

        assertThat(creation).isNotNull();
        assertThat(creation.mediaModes()).isEmpty();
        assertThat(chat).isNotNull();
        assertThat(chat.answerModes()).isEmpty();
        assertThat(chat.models()).isEmpty();
        assertThat(chat.tools()).isEmpty();
        assertThat(catalogs.tools().collectList().block()).isEmpty();
        assertThat(catalogs.skills().collectList().block()).isEmpty();
    }

    @Test
    void chatCatalogCarriesTheConfiguredDefaultModel() {
        var model = model("deepseek/deepseek-flash", Map.of("chat", Map.of("features", List.of("reasoning"))));
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        when(models.findAvailable()).thenReturn(Flux.just(model));
        when(defaults.findByWorkspaceAndCapability("workspace-a", "chat"))
                .thenReturn(Mono.just(new AiDefaultModel(
                        UUID.randomUUID(), "workspace-a", "chat", model.id(), NOW, NOW)));
        when(registryProvider.getIfAvailable()).thenReturn(null);

        var chat = catalogs.chat("workspace-a").block();

        assertThat(chat).isNotNull();
        assertThat(chat.defaultModelId()).isEqualTo(model.id());
        assertThat(chat.models()).extracting(item -> item.id()).containsExactly(model.id());
        assertThat(chat.models().getFirst().supportsReasoning()).isTrue();
    }

    @Test
    void chatCatalogFallsBackToThePlatformDefaultModel() {
        var model = model("minimax/MiniMax-M3.1-Flash", Map.of("chat", Map.of()));
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        when(models.findAvailable()).thenReturn(Flux.just(model));
        when(defaults.findByWorkspaceAndCapability("workspace-a", "chat")).thenReturn(Mono.empty());
        when(defaults.findByWorkspaceAndCapability("console", "chat"))
                .thenReturn(Mono.just(new AiDefaultModel(
                        UUID.randomUUID(), "console", "chat", model.id(), NOW, NOW)));
        when(registryProvider.getIfAvailable()).thenReturn(null);

        var chat = catalogs.chat("workspace-a").block();

        assertThat(chat).isNotNull();
        assertThat(chat.defaultModelId()).isEqualTo(model.id());
    }

    @Test
    void creationCatalogCarriesThePlatformDefaultModelForEachMediaMode() {
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        var image = model(
                "minimax/MiniMax-H3-Image",
                Map.of("image", Map.of()),
                Map.of("mediaTypes", Map.of("image", Map.of("supportedModes", List.of("text")))));
        when(models.findAvailable()).thenReturn(Flux.just(image));
        when(defaults.findAllByWorkspace("workspace-a")).thenReturn(Flux.empty());
        when(defaults.findAllByWorkspace("console"))
                .thenReturn(Flux.just(new AiDefaultModel(
                        UUID.randomUUID(), "console", "image", image.id(), NOW, NOW)));

        var creation = catalogs.creation(GenerationTask.Operation.TEXT, "workspace-a").block();

        assertThat(creation).isNotNull();
        assertThat(creation.mediaModes()).hasSize(1);
        assertThat(creation.mediaModes().getFirst().defaultModelId()).isEqualTo(image.id());
    }

    @Test
    void rejectsAMissingModeInsteadOfReturningEveryModel() {
        StepVerifier.create(catalogs.creation(null))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ApiException.class, api -> {
                            assertThat(api.getStatusCode().value()).isEqualTo(400);
                            assertThat(api.getCode()).isEqualTo("generation-mode-required");
                        }))
                .verify();

        verifyNoInteractions(entries, models);
    }

    @Test
    void readsCreationParametersOnlyFromTheModelSchema() {
        var mode = entry("creation_media_mode", "image", "图片", null, 10, Map.of());
        var operation = entry(
                "creation_operation", "edit", "编辑", "image", 20, Map.of());
        var option = entry(
                "creation_parameter_option",
                "ratio",
                "比例",
                "image",
                30,
                Map.of("options", List.of("1:1", "16:9")));
        when(entries.findActiveByKind(eq("creation_media_mode"), any()))
                .thenReturn(Flux.just(mode));
        when(entries.findActiveByKind(eq("creation_operation"), any()))
                .thenReturn(Flux.just(operation));
        when(entries.findActiveByKind(eq("creation_parameter_option"), any()))
                .thenReturn(Flux.just(option));
        var schema = Map.<String, Object>of(
                "params", List.of(Map.of(
                        "key", "ratio",
                        "type", "enum",
                        "options", List.of("1:1", "16:9"))),
                "limits", Map.of("maxQuantity", 9),
                "mediaTypes", Map.of("image", Map.of("supportedModes", List.of("edit"))));
        when(models.findAvailable()).thenReturn(Flux.just(model(schema)));

        var creation = catalogs.creation(GenerationTask.Operation.EDIT).block();

        assertThat(creation).isNotNull();
        assertThat(creation.mediaModes()).hasSize(1);
        var media = creation.mediaModes().getFirst();
        assertThat(media.operations()).extracting(item -> item.key()).containsExactly("edit");
        assertThat(media.parameterOptions()).extracting(item -> item.key()).containsExactly("ratio");
        assertThat(media.models()).hasSize(1);
        assertThat(media.models().getFirst().params())
                .extracting(param -> param.get("key"))
                .containsExactly("ratio");
        assertThat(media.models().getFirst().limits())
                .containsEntry("maxQuantity", 9);
        assertThat(media.models().getFirst().supportedModes()).containsExactly("edit");
    }

    @Test
    void exposesCatalogMetadataAndMediaTypesInTheCreationCatalog() {
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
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
        var schema = Map.<String, Object>of(
                "mediaTypes", Map.of("video", Map.of("supportedModes", List.of("text"))));
        when(models.findAvailable())
                .thenReturn(Flux.just(model("video-a", capabilities, schema)));

        var creation = catalogs.creation(GenerationTask.Operation.TEXT).block();

        assertThat(creation).isNotNull();
        var model = creation.mediaModes().getFirst().models().getFirst();
        assertThat(model.provider()).isEqualTo("minimax");
        assertThat(model.mediaTypes()).containsExactly("video");
        assertThat(model.adaptationStatus()).isEqualTo("AVAILABLE");
        assertThat(model.enabled()).isTrue();
        assertThat(model.source()).isEqualTo("provider-catalog");
        assertThat(model.verifiedAt()).isNull();
    }

    @Test
    void exposesMediaTypesInStableImageVideoAudioOrder() {
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        var capabilities = new LinkedHashMap<String, Object>();
        capabilities.put("audio", Map.of());
        capabilities.put("video", Map.of());
        capabilities.put("image", Map.of());
        var schema = Map.<String, Object>of(
                "mediaTypes",
                Map.of(
                        "image", Map.of("supportedModes", List.of("text")),
                        "video", Map.of("supportedModes", List.of("text")),
                        "audio", Map.of("supportedModes", List.of("speech"))));
        when(models.findAvailable()).thenReturn(Flux.just(model("multi", capabilities, schema)));

        var creation = catalogs.creation(GenerationTask.Operation.TEXT).block();

        assertThat(creation).isNotNull();
        assertThat(creation.mediaModes()).hasSize(3);
        assertThat(creation.mediaModes().getFirst().models().getFirst().mediaTypes())
                .containsExactly("image", "video", "audio");
    }

    @Test
    void excludesRetiredAndPlaceholderModelsFromEveryModelCatalog() {
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        when(defaults.findByWorkspaceAndCapability("workspace-a", "chat")).thenReturn(Mono.empty());
        var schema = Map.<String, Object>of(
                "mediaTypes", Map.of("video", Map.of("supportedModes", List.of("text"))));
        var retired = model(
                "retired-video",
                Map.of("video", Map.of("catalog", Map.of("retired", true))),
                schema);
        var placeholder = model(
                "placeholder-video",
                Map.of(
                        "video",
                        Map.of("catalog", Map.of("adaptationStatus", "PLACEHOLDER"))),
                schema);
        when(models.findAvailable()).thenReturn(Flux.just(retired, placeholder));

        assertThat(catalogs.creation(GenerationTask.Operation.TEXT).block().mediaModes())
                .isEmpty();
        assertThat(catalogs.models().collectList().block()).isEmpty();
        assertThat(catalogs.chat("workspace-a").block().models()).isEmpty();
    }

    @Test
    void derivesCreationMediaModesFromAvailableModelsWithoutCatalogEntries() {
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        when(models.findAvailable())
                .thenReturn(Flux.just(
                        model(
                                "test-image",
                                Map.of("image", Map.of()),
                                Map.of(
                                        "mediaTypes",
                                        Map.of("image", Map.of("supportedModes", List.of("text"))))),
                        model(
                                "test-video",
                                Map.of("video", Map.of()),
                                Map.of(
                                        "mediaTypes",
                                        Map.of("video", Map.of("supportedModes", List.of("text")))))));

        var creation = catalogs.creation(GenerationTask.Operation.TEXT).block();

        assertThat(creation).isNotNull();
        assertThat(creation.mediaModes())
                .extracting(item -> item.id())
                .containsExactly("image", "video");
        assertThat(creation.mediaModes().getFirst().models())
                .extracting(model -> model.logicalName())
                .containsExactly("test-image");
        assertThat(creation.mediaModes().getLast().models())
                .extracting(model -> model.logicalName())
                .containsExactly("test-video");
    }

    @Test
    void omitsAudioMediaModeWhenOnlyTheCatalogEntryExists() {
        var audio = entry("creation_media_mode", "audio", "音频", null, 30, Map.of());
        when(entries.findActiveByKind(eq("creation_media_mode"), any()))
                .thenReturn(Flux.just(audio));
        when(entries.findActiveByKind(eq("creation_operation"), any())).thenReturn(Flux.empty());
        when(entries.findActiveByKind(eq("creation_parameter_option"), any())).thenReturn(Flux.empty());
        when(models.findAvailable()).thenReturn(Flux.empty());

        var creation = catalogs.creation(GenerationTask.Operation.SPEECH).block();

        assertThat(creation).isNotNull();
        assertThat(creation.mediaModes()).isEmpty();
    }

    @Test
    void addsAudioMediaModeFromAModelWithoutACatalogEntry() {
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        when(models.findAvailable())
                .thenReturn(Flux.just(model(
                        "audio-model",
                        Map.of("audio", Map.of()),
                        Map.of(
                                "mediaTypes",
                                Map.of("audio", Map.of("supportedModes", List.of("speech")))))));

        var creation = catalogs.creation(GenerationTask.Operation.SPEECH).block();

        assertThat(creation).isNotNull();
        assertThat(creation.mediaModes())
                .extracting(item -> item.id())
                .containsExactly("audio");
        assertThat(creation.mediaModes().getFirst().operations())
                .extracting(item -> item.key())
                .containsExactly("speech");
        assertThat(creation.mediaModes().getFirst().models())
                .extracting(model -> model.logicalName())
                .containsExactly("audio-model");
    }

    @Test
    void derivesOperationsFromModelSchemasWhenCatalogOperationsAreIncomplete() {
        var mode = entry("creation_media_mode", "image", "自定义图片", null, 10, Map.of());
        var operation = entry("creation_operation", "text", "文生图", "image", 10, Map.of("badge", "HOT"));
        when(entries.findActiveByKind(eq("creation_media_mode"), any()))
                .thenReturn(Flux.just(mode));
        when(entries.findActiveByKind(eq("creation_operation"), any()))
                .thenReturn(Flux.just(operation));
        when(entries.findActiveByKind(eq("creation_parameter_option"), any())).thenReturn(Flux.empty());
        var schema = Map.<String, Object>of(
                "mediaTypes",
                Map.of(
                        "image",
                        Map.of("supportedModes", List.of("text", "edit", "reference"))));
        when(models.findAvailable())
                .thenReturn(Flux.just(model("image-model", Map.of("image", Map.of()), schema)));

        var creation = catalogs.creation(GenerationTask.Operation.TEXT).block();

        assertThat(creation).isNotNull();
        var media = creation.mediaModes().getFirst();
        assertThat(media.label()).isEqualTo("自定义图片");
        assertThat(media.operations())
                .extracting(item -> item.key())
                .containsExactlyInAnyOrder("text", "edit", "reference");
        assertThat(media.operations())
                .filteredOn(item -> "text".equals(item.key()))
                .singleElement()
                .satisfies(item -> assertThat(item.metadata()).containsEntry("badge", "HOT"));
        assertThat(media.models().getFirst().supportedModes())
                .containsExactlyInAnyOrder("text", "edit", "reference");
    }

    @Test
    void omitsCatalogOperationsTheModelSchemaDoesNotSupport() {
        when(entries.findActiveByKind(eq("creation_media_mode"), any())).thenReturn(Flux.empty());
        when(entries.findActiveByKind(eq("creation_operation"), any()))
                .thenReturn(Flux.just(
                        entry("creation_operation", "text", "文生图", "image", 10, Map.of()),
                        entry("creation_operation", "motion", "运镜", "image", 20, Map.of())));
        when(entries.findActiveByKind(eq("creation_parameter_option"), any())).thenReturn(Flux.empty());
        var schema = Map.<String, Object>of(
                "mediaTypes",
                Map.of("image", Map.of("supportedModes", List.of("text"))));
        when(models.findAvailable())
                .thenReturn(Flux.just(model("image-model", Map.of("image", Map.of()), schema)));

        var creation = catalogs.creation(GenerationTask.Operation.TEXT).block();

        assertThat(creation).isNotNull();
        assertThat(creation.mediaModes().getFirst().operations())
                .extracting(item -> item.key())
                .containsExactly("text");
    }

    @Test
    void filtersCreationModelsByRequestedMode() {
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        when(models.findAvailable())
                .thenReturn(Flux.just(
                        model(
                                "text-image",
                                Map.of("image", Map.of()),
                                Map.of(
                                        "mediaTypes",
                                        Map.of("image", Map.of("supportedModes", List.of("text"))))),
                        model(
                                "edit-image",
                                Map.of("image", Map.of()),
                                Map.of(
                                        "mediaTypes",
                                        Map.of("image", Map.of("supportedModes", List.of("edit")))))));

        var edit = catalogs.creation(GenerationTask.Operation.EDIT).block();
        var motion = catalogs.creation(GenerationTask.Operation.MOTION).block();

        assertThat(edit).isNotNull();
        assertThat(edit.mediaModes()).hasSize(1);
        assertThat(edit.mediaModes().getFirst().models())
                .extracting(model -> model.logicalName())
                .containsExactly("edit-image");
        assertThat(motion).isNotNull();
        assertThat(motion.mediaModes())
                .allSatisfy(media -> assertThat(media.models()).isEmpty());
    }

    @Test
    void filtersEachCreationModeToTheModelsThatDeclareIt() {
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        var declared = Map.of(
                GenerationTask.Operation.TEXT, "text-image",
                GenerationTask.Operation.REFERENCE, "reference-image",
                GenerationTask.Operation.FRAME, "frame-image",
                GenerationTask.Operation.EDIT, "edit-image",
                GenerationTask.Operation.MOTION, "motion-image",
                GenerationTask.Operation.CONTINUE, "continue-image");
        when(models.findAvailable())
                .thenReturn(Flux.fromIterable(declared.entrySet().stream()
                        .map(entry -> model(
                                entry.getValue(),
                                Map.of("image", Map.of()),
                                Map.of(
                                        "mediaTypes",
                                        Map.of(
                                                "image",
                                                Map.of(
                                                        "supportedModes",
                                                        List.of(entry.getKey().getCode()))))))
                        .toList()));

        for (var entry : declared.entrySet()) {
            var creation = catalogs.creation(entry.getKey()).block();
            assertThat(creation).isNotNull();
            assertThat(creation.mediaModes()).hasSize(1);
            assertThat(creation.mediaModes().getFirst().models())
                    .extracting(model -> model.logicalName())
                    .containsExactly(entry.getValue());
        }
    }

    @Test
    void readsMediaTypeSpecificParametersAndLimits() {
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        var schema = Map.<String, Object>of(
                "params", List.of(Map.of("key", "ratio", "type", "enum")),
                "limits", Map.of("maxQuantity", 9),
                "mediaTypes",
                Map.of(
                        "video",
                        Map.of(
                                "supportedModes",
                                List.of("text"),
                                "limits",
                                Map.of("maxQuantity", 2),
                                "parameters",
                                Map.of(
                                        "duration",
                                        Map.of("type", "integer", "min", 4, "max", 15)))));
        when(models.findAvailable())
                .thenReturn(Flux.just(model("video-a", Map.of("video", Map.of()), schema)));

        var creation = catalogs.creation(GenerationTask.Operation.TEXT).block();

        assertThat(creation).isNotNull();
        var model = creation.mediaModes().getFirst().models().getFirst();
        assertThat(model.params())
                .extracting(param -> param.get("key"))
                .containsExactly("ratio", "duration");
        assertThat(model.limits()).containsEntry("maxQuantity", 2);
        assertThat(model.supportedModes()).containsExactly("text");
    }

    @Test
    void excludesModelsWithoutDeclaredModesFromCreationCatalog() {
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        when(models.findAvailable()).thenReturn(Flux.just(model("undeclared", Map.of("image", Map.of()))));

        var creation = catalogs.creation(GenerationTask.Operation.TEXT).block();

        assertThat(creation).isNotNull();
        assertThat(creation.mediaModes()).isEmpty();
    }

    @Test
    void returnsOnlyEnabledRegisteredTools() {
        var registry = new AiCapabilityRegistry() {
            @Override
            public Flux<AiToolDescriptor> tools() {
                return Flux.just(
                        new AiToolDescriptor("enabled", "Enabled", null, true),
                        new AiToolDescriptor("disabled", "Disabled", null, false));
            }
        };
        when(registryProvider.getIfAvailable()).thenReturn(registry);

        var tools = catalogs.tools().collectList().block();

        assertThat(tools).extracting(AiToolDescriptor::key).containsExactly("enabled");
    }

    @Test
    void disabledCapabilitiesAreAbsentFromEveryForwardCatalog() {
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        when(defaults.findByWorkspaceAndCapability("workspace-a", "chat")).thenReturn(Mono.empty());
        var model = model(
                "multi",
                Map.of(
                        "chat", Map.of(),
                        "video", Map.of(),
                        "image", Map.of()),
                Map.of(
                        "mediaTypes",
                        Map.of(
                                "video", Map.of("supportedModes", List.of("text")),
                                "image", Map.of("supportedModes", List.of("text")))));
        when(models.findAvailable()).thenReturn(Flux.just(model));
        when(capabilities.disabledKeys()).thenReturn(Mono.just(Set.of("video", "image")));

        assertThat(catalogs.creation(GenerationTask.Operation.TEXT).block().mediaModes()).isEmpty();
        assertThat(catalogs.chat("workspace-a").block().models())
                .extracting(item -> item.id())
                .containsExactly(model.id());
        assertThat(catalogs.models().collectList().block())
                .singleElement()
                .satisfies(item -> assertThat(item.capabilities()).containsExactly("chat"));
    }

    @Test
    void mergesOfficialAliasesInTheChatCatalog() {
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        when(defaults.findByWorkspaceAndCapability("workspace-a", "chat")).thenReturn(Mono.empty());
        var primaryId = UUID.randomUUID();
        var aliasId = UUID.randomUUID();
        var primary = new AiModel(
                primaryId,
                "tokenhub/hy-mt3-pro",
                "Hy-MT3-Pro",
                null,
                Map.of("chat", Map.of()),
                null,
                null,
                Map.of(),
                "active",
                NOW,
                NOW);
        var alias = new AiModel(
                aliasId,
                "tokenhub/hy-mt2-pro",
                "Hy-MT3-Pro",
                null,
                Map.of("chat", Map.of()),
                null,
                null,
                Map.of(),
                "active",
                NOW,
                NOW);
        when(models.findAvailable()).thenReturn(Flux.just(alias, primary));
        when(providers.documentedModels())
                .thenReturn(List.of(new AiProviderModelDescriptor(
                        "tokenhub",
                        "腾讯云 TokenHub",
                        "hy-mt3-pro",
                        "Hy-MT3-Pro",
                        null,
                        "chat",
                        "provider-documented",
                        true,
                        null,
                        4000,
                        4000,
                        List.of(),
                        List.of(),
                        List.of(),
                        Map.of(),
                        Map.of("aliases", List.of("hy-mt2-pro")))));

        var chat = catalogs.chat("workspace-a").block();

        assertThat(chat).isNotNull();
        assertThat(chat.models()).hasSize(1);
        assertThat(chat.models().getFirst().id()).isEqualTo(primaryId);
        assertThat(chat.models().getFirst().displayName()).isEqualTo("Hy-MT3-Pro");
    }

    @Test
    void disabledChatCapabilityEmptiesTheConversationCatalog() {
        when(entries.findActiveByKind(anyString(), any())).thenReturn(Flux.empty());
        when(defaults.findByWorkspaceAndCapability("workspace-a", "chat"))
                .thenReturn(Mono.just(new AiDefaultModel(
                        UUID.randomUUID(), "workspace-a", "chat", UUID.randomUUID(), NOW, NOW)));
        var model = model("chat-model", Map.of("chat", Map.of()));
        when(models.findAvailable()).thenReturn(Flux.just(model));
        when(capabilities.disabledKeys()).thenReturn(Mono.just(Set.of("chat")));

        var chat = catalogs.chat("workspace-a").block();

        assertThat(chat).isNotNull();
        assertThat(chat.models()).isEmpty();
        assertThat(chat.defaultModelId()).isNull();
        assertThat(catalogs.models().collectList().block()).isEmpty();
    }

    @Test
    void disabledRuntimeToolIsAbsentFromTheToolCatalog() {
        var registry = new AiCapabilityRegistry() {
            @Override
            public Flux<AiToolDescriptor> tools() {
                return Flux.just(new AiToolDescriptor("generate_media", "图片/视频生成", null, true));
            }
        };
        when(registryProvider.getIfAvailable()).thenReturn(registry);
        when(capabilities.disabledKeys()).thenReturn(Mono.just(Set.of("generate_media")));

        assertThat(catalogs.tools().collectList().block()).isEmpty();
    }

    private static AiModel model(Map<String, Object> schema) {
        return model("test-image", Map.of("image", Map.of()), schema);
    }

    private static AiModel model(String logicalName, Map<String, Object> capabilities) {
        return model(logicalName, capabilities, Map.of());
    }

    private static AiModel model(
            String logicalName, Map<String, Object> capabilities, Map<String, Object> schema) {
        return new AiModel(
                UUID.randomUUID(),
                logicalName,
                logicalName,
                null,
                capabilities,
                null,
                null,
                schema,
                "active",
                NOW,
                NOW);
    }

    private static AiPriceRule priceRule(UUID modelId, String unit) {
        return new AiPriceRule(
                UUID.randomUUID(),
                "model",
                "minimax/MiniMax-H3-Max",
                modelId,
                null,
                "unit_credit",
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                unit,
                BigDecimal.ONE,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                List.of(),
                BigDecimal.ONE,
                BigDecimal.ONE,
                null,
                NOW.minusSeconds(60),
                null,
                NOW,
                NOW);
    }

    private static CatalogEntry entry(
            String kind,
            String key,
            String label,
            String parent,
            int order,
            Map<String, Object> metadata) {
        return new CatalogEntry(
                UUID.randomUUID(),
                kind,
                key,
                label,
                null,
                parent,
                order,
                true,
                metadata,
                null,
                null,
                NOW,
                NOW);
    }
}
