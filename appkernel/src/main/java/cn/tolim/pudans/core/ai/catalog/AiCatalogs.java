package cn.tolim.pudans.core.ai.catalog;

import cn.tolim.pudans.contract.ai.AiDefaultModel;
import cn.tolim.pudans.contract.ai.AiModel;
import cn.tolim.pudans.contract.ai.CatalogEntry;
import cn.tolim.pudans.contract.ai.CatalogKind;
import cn.tolim.pudans.contract.ai.dto.AiAssetCatalog;
import cn.tolim.pudans.contract.ai.dto.AiCatalogItem;
import cn.tolim.pudans.contract.ai.dto.AiChatCatalog;
import cn.tolim.pudans.contract.ai.dto.AiCreationCatalog;
import cn.tolim.pudans.contract.ai.dto.AiExploreCatalog;
import cn.tolim.pudans.contract.ai.dto.AiMemoryCatalog;
import cn.tolim.pudans.contract.ai.dto.AiModelCapability;
import cn.tolim.pudans.contract.ai.dto.AiModelCatalogItem;
import cn.tolim.pudans.contract.ai.dto.AiProviderCapabilityCode;
import cn.tolim.pudans.contract.ai.dto.AiProviderModelDescriptor;
import cn.tolim.pudans.contract.ai.dto.AiSandboxCatalog;
import cn.tolim.pudans.contract.ai.dto.AiSkillDescriptor;
import cn.tolim.pudans.contract.ai.dto.AiToolDescriptor;
import cn.tolim.pudans.contract.ai.dto.AiUnderstandingCatalog;
import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.core.ai.AiSupport;
import cn.tolim.pudans.core.ai.provider.AiProviders;
import cn.tolim.pudans.core.creation.provider.GenerationParameterSchema;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.ai.AiDefaultModelRepository;
import cn.tolim.pudans.infra.r2dbc.ai.AiModelRepository;
import cn.tolim.pudans.infra.r2dbc.ai.AiPriceRuleRepository;
import cn.tolim.pudans.infra.r2dbc.ai.catalog.CatalogEntryRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Component
@RequiredArgsConstructor
public class AiCatalogs {

    private static final String PLATFORM_WORKSPACE = "console";

    private static final List<AiProviderCapabilityCode> CREATION_MEDIA_CAPABILITIES = List.of(
            AiProviderCapabilityCode.IMAGE,
            AiProviderCapabilityCode.VIDEO,
            AiProviderCapabilityCode.AUDIO);

    private final CatalogEntryRepository entries;

    private final AiModelRepository models;

    private final AiPriceRuleRepository priceRules;

    private final AiDefaultModelRepository defaults;

    private final ObjectProvider<AiCapabilityRegistry> capabilityRegistry;

    private final AiCapabilities capabilities;

    private final AiProviders providers;

    private Clock clock = Clock.systemUTC();

    // 只暴露未标记下线的模型，避免前台选到不可用条目。
    public Flux<AiModelCatalogItem> models() {
        return capabilities.disabledKeys().flatMapMany(disabled -> models.findAvailable()
                .filter(AiSupport::catalogAvailable)
                .map(model -> modelItem(model, disabled))
                .filter(item -> !item.capabilities().isEmpty()));
    }

    // 单模型能力直接来自可用模型、参数矩阵和当前价格规则，未知或歧义引用失败关闭。
    public Mono<AiModelCapability> capability(String reference) {
        var normalized = normalized(reference);
        if (normalized.isEmpty()) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "ai-model-reference-required",
                    "必须指定模型标识。"));
        }
        var now = Instant.now(clock);
        return capabilities.disabledKeys().flatMap(disabled -> models.findAvailable()
                .filter(AiSupport::catalogAvailable)
                .filter(model -> !enabledCapabilities(model, disabled).isEmpty())
                .collectList()
                .flatMap(available -> {
                    var matches = available.stream()
                            .filter(model -> aliases(model).contains(normalized))
                            .toList();
                    if (matches.isEmpty()) {
                        return Mono.error(new ApiException(
                                HttpStatus.NOT_FOUND,
                                "ai-model-not-found",
                                "模型不存在或当前不可用。"));
                    }
                    if (matches.size() > 1) {
                        return Mono.error(new ApiException(
                                HttpStatus.CONFLICT,
                                "ai-model-reference-ambiguous",
                                "模型标识匹配到多个可用模型，请使用完整逻辑名称。"));
                    }
                    var model = matches.getFirst();
                    return priceRules
                            .findEffectiveModel(model.id(), now)
                            .map(rule -> capability(model, rule.pricingMode(), rule.unit(), disabled))
                            .defaultIfEmpty(capability(model, null, null, disabled));
                }));
    }

    // 模式参数只返回显式声明该模式的模型，未声明能力一律不出现在可选列表。
    public Mono<AiCreationCatalog> creation(GenerationTask.Operation mode) {
        return creation(mode, null);
    }

    // 创作目录带回各媒体类型的平台默认模型，前端优先选中管理员配置的模型。
    public Mono<AiCreationCatalog> creation(GenerationTask.Operation mode, String workspaceId) {
        if (mode == null) {
            return Mono.error(new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-mode-required",
                    "必须指定生成模式。"));
        }
        return creationCatalog(mode, workspaceId);
    }

    // 聚合目录不按操作过滤，供创作页一次读取完整目录。
    public Mono<AiCreationCatalog> creationAll(String workspaceId) {
        return creationCatalog(null, workspaceId);
    }

    private Mono<AiCreationCatalog> creationCatalog(
            GenerationTask.Operation mode, String workspaceId) {
        var now = Instant.now(clock);
        return capabilities.disabledKeys().flatMap(disabled -> creationDefaults(workspaceId)
                .flatMap(defaultsByMode -> Mono.zip(
                                items(CatalogKind.CREATION_MEDIA_MODE, now).collectList(),
                                items(CatalogKind.CREATION_OPERATION, now).collectList(),
                                items(CatalogKind.CREATION_PARAMETER_OPTION, now).collectList(),
                                models.findAvailable()
                                        .filter(AiSupport::catalogAvailable)
                                        .filter(model -> !enabledCapabilities(model, disabled).isEmpty())
                                        .collectList())
                        .map(tuple -> {
                    var mediaModes = tuple.getT1();
                    var operations = tuple.getT2();
                    var parameterOptions = tuple.getT3();
                    var available = tuple.getT4();
                    var result = new ArrayList<AiCreationCatalog.AiCreationMediaMode>();
                    for (var capability : CREATION_MEDIA_CAPABILITIES) {
                        if (disabled.contains(capability.code())) {
                            continue;
                        }
                        var models = available.stream()
                                .filter(model -> supports(model, capability.code()))
                                .map(model -> creationModel(model, capability.code(), disabled))
                                .filter(model -> !model.supportedModes().isEmpty())
                                .toList();
                        if (models.isEmpty()) {
                            continue;
                        }
                        var label = mediaModes.stream()
                                .filter(item -> capability.code().equals(item.key()))
                                .map(AiCatalogItem::label)
                                .filter(StringUtils::hasText)
                                .findFirst()
                                .orElse(capability.label());
                        result.add(creationMode(
                                capability.code(),
                                label,
                                defaultsByMode.get(capability.code()),
                                operations,
                                parameterOptions,
                                models,
                                mode));
                    }
                    return new AiCreationCatalog(List.copyOf(result));
                })));
    }

    // 对话目录同时带回工作区默认模型，前端优先选中已配置的真实模型。
    public Mono<AiChatCatalog> chat(String workspaceId) {
        var now = Instant.now(clock);
        return capabilities.disabledKeys().flatMap(disabled -> defaults
                .findByWorkspaceAndCapability(workspaceId, "chat")
                .switchIfEmpty(Mono.defer(() -> PLATFORM_WORKSPACE.equals(workspaceId)
                        ? Mono.empty()
                        : defaults.findByWorkspaceAndCapability(PLATFORM_WORKSPACE, "chat")))
                .map(AiDefaultModel::modelId)
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(defaultModelId -> Mono.zip(
                                items(CatalogKind.CHAT_ANSWER_MODE, now).collectList(),
                                items(CatalogKind.CHAT_REASONING_LEVEL, now).collectList(),
                                models.findAvailable()
                                        .filter(AiSupport::catalogAvailable)
                                        .filter(model -> supportsEnabled(model, "chat", disabled))
                                        .collectList(),
                                tools(disabled).collectList())
                        .map(tuple -> {
                            var chatModels = canonicalChatModels(tuple.getT3(), defaultModelId.orElse(null), disabled);
                            return new AiChatCatalog(
                                    tuple.getT1(),
                                    disabled.contains("chat") ? null : chatModels.defaultModelId(),
                                    tuple.getT2(),
                                    chatModels.items(),
                                    tuple.getT4());
                        })));
    }

    // 同一官方模型的别名在对话目录中合并，展示名取官方目录。
    private CanonicalChatModels canonicalChatModels(
            List<AiModel> available, UUID defaultModelId, Set<String> disabled) {
        var official = officialAliases();
        var groups = new LinkedHashMap<String, List<AiModel>>();
        var canonicalByGroup = new LinkedHashMap<String, AiProviderModelDescriptor>();
        for (var model : available) {
            var canonical = official.get(providerOf(model) + "/" + modelKey(model));
            var groupKey = canonical == null
                    ? "model:" + model.id()
                    : "official:" + canonicalKey(canonical.provider()) + "/" + canonicalKey(canonical.modelId());
            groups.computeIfAbsent(groupKey, key -> new ArrayList<>()).add(model);
            if (canonical != null) {
                canonicalByGroup.putIfAbsent(groupKey, canonical);
            }
        }
        var items = new ArrayList<AiModelCatalogItem>();
        var mappedDefault = defaultModelId;
        for (var entry : groups.entrySet()) {
            var canonical = canonicalByGroup.get(entry.getKey());
            var representative = representative(entry.getValue(), canonical, defaultModelId);
            if (defaultModelId != null
                    && entry.getValue().stream().anyMatch(model -> model.id().equals(defaultModelId))) {
                mappedDefault = representative.id();
            }
            var item = modelItem(representative, disabled);
            if (canonical != null && StringUtils.hasText(canonical.displayName())) {
                item = withDisplayName(item, canonical.displayName().trim());
            }
            items.add(item);
        }
        return new CanonicalChatModels(List.copyOf(items), mappedDefault);
    }

    // 官方目录按 provider/model 与 aliases 建立索引。
    private Map<String, AiProviderModelDescriptor> officialAliases() {
        var index = new LinkedHashMap<String, AiProviderModelDescriptor>();
        for (var model : providers.documentedModels()) {
            if (model == null || !StringUtils.hasText(model.provider()) || !StringUtils.hasText(model.modelId())) {
                continue;
            }
            var provider = canonicalKey(model.provider());
            index.putIfAbsent(provider + "/" + canonicalKey(model.modelId()), model);
            var aliases = model.catalog().get("aliases");
            if (aliases instanceof List<?> values) {
                for (var alias : values) {
                    if (alias != null && StringUtils.hasText(alias.toString())) {
                        index.putIfAbsent(provider + "/" + canonicalKey(alias.toString()), model);
                    }
                }
            }
        }
        return index;
    }

    private static AiModel representative(
            List<AiModel> models, AiProviderModelDescriptor canonical, UUID defaultModelId) {
        if (defaultModelId != null) {
            for (var model : models) {
                if (model.id().equals(defaultModelId)) {
                    return model;
                }
            }
        }
        if (canonical != null) {
            var primary = canonicalKey(canonical.modelId());
            for (var model : models) {
                if (modelKey(model).equals(primary)) {
                    return model;
                }
            }
        }
        return models.getFirst();
    }

    private static String providerOf(AiModel model) {
        var logicalName = model.logicalName();
        if (StringUtils.hasText(logicalName)) {
            var separator = logicalName.indexOf('/');
            if (separator > 0) {
                return canonicalKey(logicalName.substring(0, separator));
            }
        }
        var provider = AiSupport.catalogMetadata(model.capabilities()).provider();
        return provider == null ? "" : canonicalKey(provider);
    }

    private static String modelKey(AiModel model) {
        var logicalName = model.logicalName();
        if (StringUtils.hasText(logicalName)) {
            var separator = logicalName.indexOf('/');
            return canonicalKey(separator >= 0 ? logicalName.substring(separator + 1) : logicalName);
        }
        return canonicalKey(model.id().toString());
    }

    private static String canonicalKey(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static AiModelCatalogItem withDisplayName(AiModelCatalogItem item, String displayName) {
        return new AiModelCatalogItem(
                item.id(),
                item.logicalName(),
                displayName,
                item.description(),
                item.capabilities(),
                item.contextWindow(),
                item.maxOutputTokens(),
                item.parameterSchema(),
                item.supportsReasoning());
    }

    private record CanonicalChatModels(List<AiModelCatalogItem> items, UUID defaultModelId) {}

    public Flux<AiToolDescriptor> tools() {
        return capabilities.disabledKeys().flatMapMany(this::tools);
    }

    private Flux<AiToolDescriptor> tools(Set<String> disabled) {
        var registry = capabilityRegistry.getIfAvailable();
        if (registry == null) {
            return Flux.empty();
        }
        return registry
                .tools()
                .filter(AiToolDescriptor::enabled)
                .filter(tool -> !disabled.contains(tool.key()));
    }

    public Flux<AiSkillDescriptor> skills() {
        var registry = capabilityRegistry.getIfAvailable();
        if (registry == null) {
            return Flux.empty();
        }
        return registry.skills().filter(AiSkillDescriptor::enabled);
    }

    public Mono<AiAssetCatalog> assets() {
        var now = Instant.now(clock);
        return Mono.zip(
                        items(CatalogKind.ASSET_KIND, now).collectList(),
                        items(CatalogKind.ASSET_SOURCE, now).collectList())
                .map(tuple -> new AiAssetCatalog(tuple.getT1(), tuple.getT2()));
    }

    public Mono<AiUnderstandingCatalog> understanding() {
        return items(CatalogKind.UNDERSTANDING_DIMENSION, Instant.now(clock))
                .collectList()
                .map(AiUnderstandingCatalog::new);
    }

    public Mono<AiMemoryCatalog> memory() {
        var now = Instant.now(clock);
        return Mono.zip(
                        items(CatalogKind.MEMORY_TYPE, now).collectList(),
                        items(CatalogKind.MEMORY_LAYER, now).collectList())
                .map(tuple -> new AiMemoryCatalog(tuple.getT1(), tuple.getT2()));
    }

    public Mono<AiSandboxCatalog> sandbox() {
        var now = Instant.now(clock);
        return Mono.zip(
                        items(CatalogKind.SANDBOX_PROVIDER, now).collectList(),
                        items(CatalogKind.SANDBOX_TEMPLATE, now).collectList(),
                        items(CatalogKind.SANDBOX_RESOURCE_PROFILE, now).collectList())
                .map(tuple -> new AiSandboxCatalog(tuple.getT1(), tuple.getT2(), tuple.getT3()));
    }

    public Mono<AiExploreCatalog> explore() {
        var now = Instant.now(clock);
        return Mono.zip(
                        items(CatalogKind.EXPLORE_CATEGORY, now).collectList(),
                        items(CatalogKind.EXPLORE_FILTER, now).collectList())
                .map(tuple -> new AiExploreCatalog(tuple.getT1(), tuple.getT2()));
    }

    private Flux<AiCatalogItem> items(CatalogKind kind, Instant at) {
        return entries.findActiveByKind(kind.code(), at).map(AiCatalogs::item);
    }

    private static AiCatalogItem item(CatalogEntry entry) {
        return new AiCatalogItem(
                entry.entryKey(),
                entry.label(),
                entry.description(),
                entry.parentKey(),
                entry.sortOrder(),
                entry.metadata());
    }

    private static AiModelCatalogItem modelItem(AiModel model, Set<String> disabled) {
        var capabilities = enabledCapabilities(model, disabled);
        return new AiModelCatalogItem(
                model.id(),
                model.logicalName(),
                model.displayName(),
                model.description(),
                List.copyOf(capabilities),
                model.contextWindow(),
                model.maxOutputTokens(),
                model.parameterSchema(),
                supportsReasoning(model));
    }

    // 推理能力来自能力元数据的特性列表或思考档位。
    private static boolean supportsReasoning(AiModel model) {
        if (model.capabilities() == null) {
            return false;
        }
        for (var details : model.capabilities().values()) {
            if (!(details instanceof Map<?, ?> values)) {
                continue;
            }
            if (values.get("features") instanceof List<?> features
                    && features.stream().anyMatch(item -> "reasoning".equalsIgnoreCase(String.valueOf(item)))) {
                return true;
            }
            if (values.get("catalog") instanceof Map<?, ?> catalog && catalog.get("effort") != null) {
                return true;
            }
        }
        return false;
    }
    // 单模型能力要带参数矩阵和尺寸限制，供创作页动态渲染表单。
    private static AiCreationCatalog.AiCreationModel creationModel(
            AiModel model, String mediaType, Set<String> disabled) {
        var metadata = AiSupport.catalogMetadata(model.capabilities());
        return new AiCreationCatalog.AiCreationModel(
                model.id(),
                model.logicalName(),
                model.displayName(),
                parameterDefinitions(model.parameterSchema(), mediaType),
                limits(model.parameterSchema(), mediaType),
                model.parameterSchema(),
                supportedModes(model, mediaType),
                metadata.provider(),
                mediaTypes(model, disabled),
                metadata.adaptationStatus(),
                metadata.enabled(),
                metadata.source(),
                metadata.verifiedAt());
    }

    // 能力详情按媒体类型展开，价格信息由当前有效规则补充。
    private static AiModelCapability capability(
            AiModel model, String pricingMode, String pricingUnit, Set<String> disabled) {
        var metadata = AiSupport.catalogMetadata(model.capabilities());
        var media = mediaTypes(model, disabled).stream()
                .map(type -> mediaCapability(model, type))
                .toList();
        return new AiModelCapability(
                model.id(),
                model.logicalName(),
                model.displayName(),
                model.description(),
                metadata.provider(),
                metadata.adaptationStatus(),
                metadata.enabled(),
                metadata.source(),
                metadata.verifiedAt(),
                media.stream().map(AiModelCapability.MediaCapability::mediaType).toList(),
                media.stream()
                        .flatMap(item -> item.supportedModes().stream())
                        .distinct()
                        .sorted()
                        .toList(),
                media.stream().anyMatch(AiModelCapability.MediaCapability::audioSupported),
                media.stream().anyMatch(AiModelCapability.MediaCapability::frameSupported),
                media,
                pricingMode,
                pricingUnit);
    }

    // 媒体能力从参数矩阵推导时长、分辨率与参考图范围。
    private static AiModelCapability.MediaCapability mediaCapability(
            AiModel model, String mediaType) {
        var type = GenerationTask.MediaType.fromCode(mediaType);
        var schema = GenerationParameterSchema.of(model.parameterSchema(), type);
        var definitions = parameterDefinitions(model.parameterSchema(), mediaType);
        var limits = limits(model.parameterSchema(), mediaType);
        var defaults = schema.normalize(Map.of());
        var parameterValues = definitions.stream()
                .map(AiCatalogs::parameterValues)
                .toList();
        var modes = schema.supportedModes().stream()
                .map(GenerationTask.Operation::getCode)
                .sorted()
                .toList();
        var duration = parameterValues.stream()
                .filter(parameter -> "duration".equals(parameter.get("key")))
                .findFirst()
                .orElse(Map.of());
        var resolution = parameterValues.stream()
                .filter(parameter -> "resolution".equals(parameter.get("key")))
                .findFirst()
                .orElse(Map.of());
        var reference = limits.get("referenceCount");
        var referenceValues = mapValue(reference);
        if (referenceValues.isEmpty()) {
            referenceValues = parameterValues.stream()
                    .filter(parameter -> "referenceCount".equals(parameter.get("key")))
                    .findFirst()
                    .orElse(Map.of());
        }
        return new AiModelCapability.MediaCapability(
                mediaType,
                modes,
                definitions,
                defaults,
                limits,
                audioSupported(parameterValues),
                modes.contains(GenerationTask.Operation.FRAME.getCode()),
                integer(duration.get("min")),
                integer(duration.get("max")),
                strings(resolution.get("enum"), resolution.get("options")),
                integer(referenceValues.get("min")),
                integer(referenceValues.get("max")));
    }

    // 兼容 key 与 name 两种字段名，统一成前端使用的 key。
    private static Map<String, Object> parameterValues(Map<String, Object> definition) {
        var values = new LinkedHashMap<String, Object>();
        if (definition.get("key") == null && definition.get("name") != null) {
            values.put("key", definition.get("name"));
        } else {
            values.putAll(definition);
        }
        return Map.copyOf(values);
    }

    // 音频支持以布尔类型参数为准，避免把文本音频配置误判为能力。
    private static boolean audioSupported(List<Map<String, Object>> parameters) {
        return parameters.stream()
                .anyMatch(parameter -> "audio".equals(parameter.get("key"))
                        && "boolean".equals(parameter.get("type")));
    }

    // 只接受数字类型，其余类型返回 null 而非默认零。
    private static Integer integer(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }

    // 合并 enum 与 options 两个来源，去空白后保持顺序。
    private static List<String> strings(Object first, Object second) {
        var values = new ArrayList<String>();
        addStrings(values, first);
        addStrings(values, second);
        return List.copyOf(values);
    }

    // 字符串列表与逗号分隔文本都能归一成列表。
    private static void addStrings(List<String> target, Object value) {
        if (value instanceof List<?> items) {
            for (var item : items) {
                if (item != null && !item.toString().isBlank()) {
                    target.add(item.toString().trim());
                }
            }
        } else if (value instanceof String text && !text.isBlank()) {
            for (var item : text.split(",")) {
                if (!item.isBlank()) {
                    target.add(item.trim());
                }
            }
        }
    }

    // 别名覆盖标识、逻辑名与供应商模型键，便于按短名匹配。
    private static Set<String> aliases(AiModel model) {
        var aliases = new LinkedHashSet<String>();
        addAlias(aliases, model.id().toString());
        addAlias(aliases, model.logicalName());
        addAlias(aliases, model.displayName());
        if (model.logicalName() != null) {
            var separator = model.logicalName().indexOf('/');
            if (separator >= 0 && separator + 1 < model.logicalName().length()) {
                addAlias(aliases, model.logicalName().substring(separator + 1));
            }
        }
        var metadata = AiSupport.catalogMetadata(model.capabilities());
        if (model.capabilities() != null) {
            for (var details : model.capabilities().values()) {
                if (!(details instanceof Map<?, ?> values)
                        || !(values.get("catalog") instanceof Map<?, ?> catalog)) {
                    continue;
                }
                addAlias(aliases, catalog.get("model"));
                var provider = AiSupport.optionalText(catalog.get("provider"));
                if (provider == null) {
                    provider = metadata.provider();
                }
                var modelKey = AiSupport.optionalText(catalog.get("model"));
                if (provider != null && modelKey != null) {
                    var normalizedProvider = normalized(provider);
                    var normalizedModel = normalized(modelKey);
                    if (normalizedModel.startsWith(normalizedProvider)) {
                        addAlias(aliases, modelKey.substring(provider.length()));
                    }
                }
            }
        }
        return Set.copyOf(aliases);
    }

    // 别名统一标准化后去重，空值不进入集合。
    private static void addAlias(Set<String> aliases, Object value) {
        var normalized = normalized(value);
        if (!normalized.isEmpty()) {
            aliases.add(normalized);
        }
    }

    // 匹配前去掉大小写与非字母数字，容忍展示名差异。
    private static String normalized(Object value) {
        if (value == null) {
            return "";
        }
        return value.toString().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    // 媒体类型按固定枚举顺序输出，保持前端选项稳定。
    private static List<String> mediaTypes(AiModel model, Set<String> disabled) {
        if (model.capabilities() == null) {
            return List.of();
        }
        var types = new ArrayList<String>();
        for (var mediaType : GenerationTask.MediaType.values()) {
            if (model.capabilities().containsKey(mediaType.getCode())
                    && !disabled.contains(mediaType.getCode())) {
                types.add(mediaType.getCode());
            }
        }
        return List.copyOf(types);
    }

    // 工作区默认优先，未配置时继承管控工作区的平台默认。
    private Mono<Map<String, UUID>> creationDefaults(String workspaceId) {
        if (!StringUtils.hasText(workspaceId)) {
            return Mono.just(Map.of());
        }
        var scoped = defaults.findAllByWorkspace(workspaceId)
                .collectMap(AiDefaultModel::capability, AiDefaultModel::modelId);

        if (PLATFORM_WORKSPACE.equals(workspaceId)) {
            return scoped;
        }

        return scoped.flatMap(current -> defaults.findAllByWorkspace(PLATFORM_WORKSPACE)
                .collectMap(AiDefaultModel::capability, AiDefaultModel::modelId)
                .map(platform -> {
                    var merged = new LinkedHashMap<String, UUID>(platform);
                    merged.putAll(current);
                    return Map.copyOf(merged);
                }));
    }

    // 请求模式只收敛模型列表，媒体与操作能力统一来自可用模型的参数声明。
    private static AiCreationCatalog.AiCreationMediaMode creationMode(
            String key,
            String label,
            UUID defaultModelId,
            List<AiCatalogItem> operations,
            List<AiCatalogItem> parameterOptions,
            List<AiCreationCatalog.AiCreationModel> models,
            GenerationTask.Operation mode) {
        var modeOperations = operationItems(key, models, operations);
        var modeOptions = parameterOptions.stream()
                .filter(item -> key.equals(item.parentKey()))
                .toList();
        var modeModels = models.stream()
                .filter(model -> mode == null || model.supportedModes().contains(mode.getCode()))
                .toList();
        return new AiCreationCatalog.AiCreationMediaMode(
                key, label, defaultModelId, modeOperations, modeOptions, modeModels);
    }

    // 操作以模型声明为准，目录项只在同名操作上补充展示元数据。
    private static List<AiCatalogItem> operationItems(
            String key,
            List<AiCreationCatalog.AiCreationModel> models,
            List<AiCatalogItem> catalogOperations) {
        var supported = new LinkedHashSet<String>();
        models.forEach(model -> supported.addAll(model.supportedModes()));
        var configured = new LinkedHashMap<String, AiCatalogItem>();
        for (var item : catalogOperations) {
            if (key.equals(item.parentKey()) && supported.contains(item.key())) {
                configured.putIfAbsent(item.key(), item);
            }
        }
        var result = new ArrayList<AiCatalogItem>();
        for (var operation : GenerationTask.Operation.values()) {
            if (!supported.contains(operation.getCode())) {
                continue;
            }
            var item = configured.get(operation.getCode());
            result.add(item == null
                    ? new AiCatalogItem(
                            operation.getCode(),
                            operation.getCode(),
                            null,
                            key,
                            operation.ordinal(),
                            Map.of())
                    : item);
        }
        return List.copyOf(result);
    }

    // 未知媒体类型返回空模式，避免抛异常破坏整个目录。
    private static List<String> supportedModes(AiModel model, String mediaType) {
        if (mediaType == null) {
            return List.of();
        }
        GenerationTask.MediaType type;
        try {
            type = GenerationTask.MediaType.fromCode(mediaType);
        } catch (IllegalArgumentException ignored) {
            return List.of();
        }
        return GenerationParameterSchema.of(model.parameterSchema(), type).supportedModes().stream()
                .map(GenerationTask.Operation::getCode)
                .sorted()
                .toList();
    }

    private static boolean supports(AiModel model, String capability) {
        return model.capabilities() != null && model.capabilities().containsKey(capability);
    }

    private static boolean supportsEnabled(AiModel model, String capability, Set<String> disabled) {
        return supports(model, capability) && !disabled.contains(capability);
    }

    // 停用能力不再出现在模型详情的可用能力列表中。
    private static List<String> enabledCapabilities(AiModel model, Set<String> disabled) {
        if (model.capabilities() == null) {
            return List.of();
        }
        var keys = new ArrayList<String>();
        for (var key : model.capabilities().keySet()) {
            if (key != null && !disabled.contains(key.trim().toLowerCase(Locale.ROOT))) {
                keys.add(key);
            }
        }
        keys.sort(String::compareTo);
        return List.copyOf(keys);
    }

    // 全局参数与媒体专属参数合并，同名定义以媒体配置覆盖。
    private static List<Map<String, Object>> parameterDefinitions(
            Map<String, Object> schema, String mediaType) {
        var definitions = new LinkedHashMap<String, Map<String, Object>>();
        collectDefinitions(definitions, schema);
        collectDefinitions(definitions, mediaSchema(schema, mediaType));
        return List.copyOf(definitions.values());
    }

    // 保留全部无名参数，用序号占位避免被合并丢失。
    private static void collectDefinitions(
            Map<String, Map<String, Object>> target, Map<String, Object> schema) {
        for (var definition : rawParameterDefinitions(schema)) {
            var key = definition.get("key");
            if (key == null) {
                key = definition.get("name");
            }
            var name = key == null ? null : key.toString().trim();
            target.put(name == null || name.isEmpty() ? "#" + target.size() : name, definition);
        }
    }

    // 兼容 params、parameters 与 properties 三种 schema 写法。
    private static List<Map<String, Object>> rawParameterDefinitions(Map<String, Object> schema) {
        if (schema == null || schema.isEmpty()) {
            return List.of();
        }
        var result = new ArrayList<Map<String, Object>>();
        result.addAll(listValue(schema, "params"));
        result.addAll(listValue(schema, "parameters"));
        addParameterMap(result, mapValue(schema, "params"));
        addParameterMap(result, mapValue(schema, "parameters"));
        var properties = mapValue(schema, "properties");
        for (var entry : properties.entrySet()) {
            var definition = new LinkedHashMap<String, Object>();
            definition.put("key", entry.getKey());
            if (entry.getValue() instanceof Map<?, ?> values) {
                values.forEach((key, value) -> definition.put(String.valueOf(key), value));
            }
            result.add(Map.copyOf(definition));
        }
        return List.copyOf(result);
    }

    // 对象形式的参数定义展开成统一列表。
    private static void addParameterMap(
            List<Map<String, Object>> target, Map<String, Object> parameters) {
        for (var entry : parameters.entrySet()) {
            var definition = new LinkedHashMap<String, Object>();
            definition.put("key", entry.getKey());
            if (entry.getValue() instanceof Map<?, ?> values) {
                values.forEach((key, value) -> definition.put(String.valueOf(key), value));
            }
            target.add(Map.copyOf(definition));
        }
    }

    // 全局限制与媒体限制叠加，媒体配置优先。
    private static Map<String, Object> limits(Map<String, Object> schema, String mediaType) {
        var values = new LinkedHashMap<String, Object>();
        values.putAll(mapValue(schema, "limits"));
        values.putAll(mapValue(mediaSchema(schema, mediaType), "limits"));
        return Map.copyOf(values);
    }

    // 缺少媒体配置时返回空 schema，调用方无需判空。
    private static Map<String, Object> mediaSchema(Map<String, Object> schema, String mediaType) {
        if (schema == null || mediaType == null
                || !(schema.get("mediaTypes") instanceof Map<?, ?> mediaTypes)) {
            return Map.of();
        }
        return mapValue(mediaTypes.get(mediaType));
    }

    private static List<Map<String, Object>> listValue(Map<String, Object> schema, String key) {
        if (!(schema.get(key) instanceof List<?> values)) {
            return List.of();
        }
        var result = new ArrayList<Map<String, Object>>();
        for (var value : values) {
            if (value instanceof Map<?, ?> map) {
                var item = new LinkedHashMap<String, Object>();
                map.forEach((entryKey, entryValue) ->
                        item.put(String.valueOf(entryKey), entryValue));
                result.add(Map.copyOf(item));
            }
        }
        return List.copyOf(result);
    }

    // schema 缺失时返回空映射，简化调用方分支。
    private static Map<String, Object> mapValue(Map<String, Object> schema, String key) {
        if (schema == null) {
            return Map.of();
        }
        return mapValue(schema.get(key));
    }

    // 非映射值一律视为空，避免类型转换异常。
    private static Map<String, Object> mapValue(Object value) {
        if (!(value instanceof Map<?, ?> values)) {
            return Map.of();
        }
        var result = new LinkedHashMap<String, Object>();
        values.forEach((entryKey, entryValue) ->
                result.put(String.valueOf(entryKey), entryValue));
        return Map.copyOf(result);
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }
}
