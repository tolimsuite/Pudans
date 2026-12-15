package cn.tolim.pudans.core.creation.provider;

import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.infra.exception.ApiException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;

public final class GenerationParameterSchema {

    public static final String VOICE_ID = "voiceId";

    private static final Set<String> PARAMETER_TYPES = Set.of(
            "string", "integer", "number", "boolean", "enum", "array", "object");

    private final GenerationTask.MediaType mediaType;

    private final Set<GenerationTask.Operation> supportedModes;

    private final Map<String, Object> defaults;

    private final Map<String, Object> parameters;

    private final Map<String, Object> limits;

    // 构造器只接收已合并的声明视图，实例创建后不再变更。
    private GenerationParameterSchema(
            GenerationTask.MediaType mediaType,
            Set<GenerationTask.Operation> supportedModes,
            Map<String, Object> defaults,
            Map<String, Object> parameters,
            Map<String, Object> limits) {
        this.mediaType = mediaType;
        this.supportedModes = supportedModes;
        this.defaults = defaults;
        this.parameters = parameters;
        this.limits = limits;
    }

    // 无能力声明时返回空 schema，调用方按不支持处理。
    public static GenerationParameterSchema empty() {
        return new GenerationParameterSchema(null, Set.of(), Map.of(), Map.of(), Map.of());
    }

    // 校验管理端保存的能力矩阵结构，非法声明直接失败关闭。
    public static void validateDefinition(Map<String, Object> schema) {
        if (schema == null || schema.isEmpty()) {
            return;
        }
        validateSupportedModes(schema.get("supportedModes"));
        var rootDefinitions = parameterDefinitions(schema, "parameters", "params", "properties");
        var allDefinitions = new LinkedHashMap<String, Map<String, Object>>(rootDefinitions);
        if (schema.get("mediaTypes") != null) {
            if (!(schema.get("mediaTypes") instanceof Map<?, ?> mediaTypes)) {
                throw schemaInvalid("mediaTypes 必须是对象。");
            }
            for (var entry : mediaTypes.entrySet()) {
                if (entry.getKey() == null) {
                    throw schemaInvalid("媒体类型不能为空。");
                }
                var mediaCode = entry.getKey().toString().trim().toLowerCase(Locale.ROOT);
                try {
                    GenerationTask.MediaType.fromCode(mediaCode);
                } catch (IllegalArgumentException error) {
                    throw mediaTypeInvalid(mediaCode);
                }
                if (!(entry.getValue() instanceof Map<?, ?>)) {
                    throw schemaInvalid("媒体类型 " + mediaCode + " 的参数必须是对象。");
                }
                var media = mapValue(entry.getValue());
                validateSupportedModes(media.get("supportedModes"));
                var mediaDefinitions =
                        parameterDefinitions(media, "parameters", "params", "properties");
                var mergedDefinitions = new LinkedHashMap<>(rootDefinitions);
                mediaDefinitions.forEach(mergedDefinitions::putIfAbsent);
                validateDefaults(media.get("defaults"), mergedDefinitions);
                validateLimits(media.get("limits"));
                if (GenerationTask.MediaType.VIDEO.getCode().equals(mediaCode)) {
                    requireVideoParameter(mergedDefinitions, "resolution");
                    requireVideoParameter(mergedDefinitions, "duration");
                }
                allDefinitions.putAll(mediaDefinitions);
            }
        }
        validateDefaults(schema.get("defaults"), allDefinitions);
        validateLimits(schema.get("limits"));
    }

    // 媒体专属配置覆盖根配置，未声明媒体时回退全量能力。
    public static GenerationParameterSchema of(
            Map<String, Object> schema, GenerationTask.MediaType mediaType) {
        if (schema == null || schema.isEmpty()) {
            return empty();
        }
        var media = mediaSchema(schema, mediaType);
        var modes = operations(media.get("supportedModes"));
        if (modes.isEmpty()) {
            modes = operations(schema.get("supportedModes"));
        }
        return new GenerationParameterSchema(
                mediaType,
                modes,
                merged(schema, media, "defaults"),
                merged(schema, media, "parameters"),
                merged(schema, media, "limits"));
    }

    public Set<GenerationTask.Operation> supportedModes() {
        return supportedModes;
    }

    // 只补齐缺失值，显式传入的零值与空串必须保留。
    public Map<String, Object> normalize(Map<String, Object> settings) {
        var provided = new LinkedHashSet<String>();
        var values = new LinkedHashMap<String, Object>();
        if (settings != null) {
            settings.forEach((key, value) -> {
                if (key != null && value != null) {
                    values.put(key, value);
                    provided.add(key);
                }
            });
        }
        defaults.forEach((key, value) -> {
            if (parameters.containsKey(key)) {
                values.putIfAbsent(key, value);
            }
        });
        parameters.forEach((key, value) -> {
            var parameter = mapValue(value);
            if (parameter.containsKey("default")) {
                values.putIfAbsent(key, parameter.get("default"));
            }
        });
        applyLowestCostDefaults(values, provided);
        for (var key : List.of("n", "quantity")) {
            if (parameters.containsKey(key)) {
                values.putIfAbsent(key, 1);
            }
        }
        return Map.copyOf(values);
    }

    // 仅对未声明默认值的参数取最低成本值，已声明默认值必须保留。
    private void applyLowestCostDefaults(
            Map<String, Object> values, Set<String> provided) {
        if (!provided.contains("resolution") && !values.containsKey("resolution")) {
            var resolution = lowestCostOption("resolution");
            if (resolution != null) {
                values.put("resolution", resolution);
            }
        }
        if (!provided.contains("duration")
                && !values.containsKey("duration")
                && durationAffectsCost()) {
            var duration = parameter("duration").get("min");
            if (duration != null) {
                values.put("duration", duration);
            }
        }
    }

    // 视频与音频按时长计费，图像不受时长影响。
    private boolean durationAffectsCost() {
        return mediaType == GenerationTask.MediaType.VIDEO
                || mediaType == GenerationTask.MediaType.AUDIO;
    }

    // 按分辨率权重选最低档，无法解析的选项保持原顺序首位。
    private String lowestCostOption(String key) {
        var parameter = parameter(key);
        var options = stringList(parameter.get("enum"));
        if (options.isEmpty()) {
            options = stringList(parameter.get("options"));
        }
        if (options.isEmpty()) {
            return null;
        }
        var selected = options.getFirst();
        var selectedWeight = resolutionWeight(selected);
        for (var option : options) {
            var weight = resolutionWeight(option);
            if (weight != null
                    && (selectedWeight == null || weight.compareTo(selectedWeight) < 0)) {
                selected = option;
                selectedWeight = weight;
            }
        }
        return selected;
    }

    // 把 1K/2K 等档位换算为数值，便于比较成本高低。
    private static BigDecimal resolutionWeight(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        var text = value.trim().toUpperCase(Locale.ROOT);
        var end = 0;
        while (end < text.length()
                && (Character.isDigit(text.charAt(end)) || text.charAt(end) == '.')) {
            end++;
        }
        if (end == 0) {
            return null;
        }
        BigDecimal amount;
        try {
            amount = new BigDecimal(text.substring(0, end));
        } catch (NumberFormatException error) {
            return null;
        }
        return text.substring(end).startsWith("K")
                ? amount.multiply(BigDecimal.valueOf(1000))
                : amount;
    }

    // 先校验模式与输入数量，再逐项校验参数，避免错误码被覆盖。
    public void validate(
            GenerationTask.Operation operation,
            Map<String, Object> settings,
            List<String> inputAssetIds) {
        requireSupportedMode(operation);
        var values = settings == null ? Map.<String, Object>of() : settings;
        var inputs = inputAssetIds == null ? 0 : inputAssetIds.size();
        validateInputs(operation, inputs);
        validateValues(operation, values);
    }

    // 模板只描述可复用参数，不携带具体输入素材，因此复用参数校验但跳过输入数量。
    public Map<String, Object> normalizeAndValidate(
            GenerationTask.Operation operation, Map<String, Object> settings) {
        requireSupportedMode(operation);
        var normalized = normalize(settings);
        validateValues(operation, normalized);
        return normalized;
    }

    private void requireSupportedMode(GenerationTask.Operation operation) {
        if (!supportedModes.contains(operation)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-model-mode-unsupported",
                    "当前模型不支持所选生成模式。");
        }
    }

    private void validateValues(GenerationTask.Operation operation, Map<String, Object> values) {
        for (var key : values.keySet()) {
            if (!parameters.containsKey(key)) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-parameter-unsupported",
                        "当前模型不支持参数 " + key + "。");
            }
        }
        validateVoiceId(operation, values);
        validateEnums(values);
        validateRange(values, "duration", "generation-duration-invalid", "生成时长不在模型支持范围内。");
        validateRanges(values);
        validateQuantity(values);
        validateVideoDefaults(values);
        validateToggle(values, "audio", "generation-audio-unsupported", "当前模型不支持音频生成。");
        validateToggle(values, "multiCamera", "generation-multicamera-unsupported", "当前模型不支持多镜头生成。");
    }

    // 语音模式缺少必填音色时失败，非语音模式允许忽略该参数。
    private void validateVoiceId(
            GenerationTask.Operation operation, Map<String, Object> settings) {
        var value = settings.get(VOICE_ID);
        if (value == null) {
            if (operation == GenerationTask.Operation.SPEECH
                    && Boolean.TRUE.equals(parameter(VOICE_ID).get("required"))) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-voice-required",
                        "语音生成需要明确的音色标识。");
            }
            return;
        }
        if (!(value instanceof String text) || !StringUtils.hasText(text)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "voice-id-invalid", "音色标识无效。");
        }
    }

    // 视频能力未声明分辨率或时长时拒绝生成，防止供应商默认档位产生意外成本。
    private void validateVideoDefaults(Map<String, Object> settings) {
        if (mediaType != GenerationTask.MediaType.VIDEO) {
            return;
        }
        requireVideoSetting(
                settings, "resolution", "generation-resolution-invalid", "模型未声明分辨率能力，无法安全生成。");
        requireVideoSetting(
                settings, "duration", "generation-duration-invalid", "模型未声明时长能力，无法安全生成。");
    }

    // 缺失关键视频参数直接失败，避免静默使用供应商默认值。
    private static void requireVideoSetting(
            Map<String, Object> settings, String key, String code, String message) {
        if (settings.get(key) == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, code, message);
        }
    }

    // 不同操作对输入数量有硬约束，文本与语音不能携带素材。
    private void validateInputs(GenerationTask.Operation operation, int inputs) {
        if (operation == GenerationTask.Operation.TEXT) {
            if (inputs > 0) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-text-input-unsupported",
                        "纯文本生成不能携带输入素材，请改用参考或编辑模式。");
            }
            return;
        }
        if (operation == GenerationTask.Operation.SPEECH) {
            if (inputs > 0) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-speech-input-unsupported",
                        "语音生成不能携带输入素材。");
            }
            return;
        }
        if (operation == GenerationTask.Operation.FRAME) {
            if (inputs < 1 || inputs > 2) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-frame-inputs-invalid",
                        "首尾帧生成需要提供一到两张输入图片。");
            }
            return;
        }
        var reference = referenceLimit();
        var min = reference.get("min");
        var max = reference.get("max");
        if (!(min instanceof Number minValue) || !(max instanceof Number maxValue)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-reference-count-invalid",
                    "模型未声明参考素材数量范围，无法安全生成。");
        }
        if (inputs < minValue.intValue() || inputs > maxValue.intValue()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-reference-count-invalid",
                    "参考素材数量必须在 " + minValue.intValue() + " 到 "
                            + maxValue.intValue() + " 之间。");
        }
    }

    // 枚举参数必须命中声明选项，未知值不能透传。
    private void validateEnums(Map<String, Object> settings) {
        for (var entry : parameters.entrySet()) {
            var key = entry.getKey();
            var parameter = parameter(key);
            var options = stringList(parameter.get("enum"));
            if (options.isEmpty()) {
                options = stringList(parameter.get("options"));
            }
            if (options.isEmpty()) {
                continue;
            }
            var value = settings.get(key);
            if (value == null) {
                if (Boolean.TRUE.equals(parameter.get("optional"))) {
                    continue;
                }
                throw new ApiException(
                        HttpStatus.BAD_REQUEST, invalidCode(key), invalidMessage(key));
            }
            if (!options.contains(value.toString().trim())) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST, invalidCode(key), invalidMessage(key));
            }
        }
    }

    // 同时校验声明类型与数值范围，避免小数传入整数字段。
    private void validateRanges(Map<String, Object> settings) {
        for (var entry : settings.entrySet()) {
            var key = entry.getKey();
            var parameter = parameter(key);
            if (!parameter.containsKey("min") && !parameter.containsKey("max")) {
                continue;
            }
            var value = entry.getValue();
            if (!(value instanceof Number number)) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST, invalidCode(key), invalidMessage(key));
            }
            validateDeclaredType(key, number);
            if (isAllowed(parameter, number)) {
                continue;
            }
            var resolved = number.doubleValue();
            if (resolved < doubleValue(parameter.get("min"), -Double.MAX_VALUE)
                    || resolved > doubleValue(parameter.get("max"), Double.MAX_VALUE)) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST, invalidCode(key), invalidMessage(key));
            }
        }
    }

    // 为单个参数复用统一范围校验，保留调用方指定的错误码。
    private void validateRange(
            Map<String, Object> settings, String key, String code, String message) {
        var parameter = parameter(key);
        if (parameter.isEmpty()) {
            return;
        }
        var value = settings.get(key);
        if (!(value instanceof Number number)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, code, message);
        }
        validateDeclaredType(key, number);
        if (isAllowed(parameter, number)) {
            return;
        }
        var valueValue = number.doubleValue();
        if (valueValue < doubleValue(parameter.get("min"), -Double.MAX_VALUE)
                || valueValue > doubleValue(parameter.get("max"), Double.MAX_VALUE)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, code, message);
        }
    }

    // 数量参数必须有显式上下限，未声明时拒绝而不是猜测。
    private void validateQuantity(Map<String, Object> settings) {
        for (var key : List.of("n", "quantity")) {
            var parameter = parameter(key);
            var value = settings.get(key);
            if (value == null) {
                continue;
            }
            if (!parameter.containsKey("min") || !parameter.containsKey("max")) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "generation-quantity-invalid",
                        "模型未声明生成数量范围，无法安全生成。");
            }
            validateRange(
                    settings,
                    key,
                    "generation-quantity-invalid",
                    quantityMessage(key));
        }
    }

    // 错误文案复用声明范围，保证与实际能力一致。
    private String quantityMessage(String key) {
        var parameter = parameter(key);
        var min = intValue(parameter.get("min"), 1);
        var max = intValue(parameter.get("max"), Integer.MAX_VALUE);
        return "生成数量必须在 " + min + " 到 " + max + " 之间。";
    }

    // 只有整数字段需要额外校验小数，其他数值类型直接放行。
    private void validateDeclaredType(String key, Number number) {
        if ("integer".equals(parameter(key).get("type"))) {
            validateInteger(key, number);
        }
    }

    // 整数字段拒绝小数，避免供应商截断后与实际计费不一致。
    private void validateInteger(String key, Number number) {
        if (!isIntegral(number)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, invalidCode(key), invalidMessage(key));
        }
    }

    // 用 BigDecimal 判断整数，兼容科学计数法与浮点表示。
    private static boolean isIntegral(Number number) {
        try {
            return new BigDecimal(number.toString()).stripTrailingZeros().scale() <= 0;
        } catch (NumberFormatException error) {
            return false;
        }
    }

    // 开关参数只在模型声明 boolean 时允许为 true，false 可安全忽略。
    private void validateToggle(
            Map<String, Object> settings, String key, String code, String message) {
        var value = settings.get(key);
        if (value == null) {
            return;
        }
        if (!(value instanceof Boolean enabled)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "generation-parameter-invalid",
                    "参数 " + key + " 必须是布尔值。");
        }
        if (!enabled) {
            return;
        }
        if (!"boolean".equals(parameter(key).get("type"))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, code, message);
        }
    }

    private Map<String, Object> parameter(String key) {
        return mapValue(parameters.get(key));
    }

    private Map<String, Object> referenceLimit() {
        var limit = mapValue(limits.get("referenceCount"));
        return limit.isEmpty() ? parameter("referenceCount") : limit;
    }

    private static String invalidCode(String key) {
        return switch (key) {
            case "resolution" -> "generation-resolution-invalid";
            case "ratio" -> "generation-ratio-invalid";
            case "duration" -> "generation-duration-invalid";
            case "quantity", "n" -> "generation-quantity-invalid";
            default -> "generation-parameter-invalid";
        };
    }

    private String invalidMessage(String key) {
        return switch (key) {
            case "resolution" -> "分辨率不在模型支持范围内。";
            case "ratio" -> "画面比例不在模型支持范围内。";
            case "duration" -> "生成时长不在模型支持范围内。";
            case "quantity", "n" -> quantityMessage(key);
            default -> "参数 " + key + " 的值不在模型支持范围内。";
        };
    }

    private static Map<String, Object> mediaSchema(
            Map<String, Object> schema, GenerationTask.MediaType mediaType) {
        if (mediaType == null || !(schema.get("mediaTypes") instanceof Map<?, ?> mediaTypes)) {
            return Map.of();
        }
        return mapValue(mediaTypes.get(mediaType.getCode()));
    }

    private static Map<String, Object> merged(
            Map<String, Object> schema, Map<String, Object> media, String key) {
        var values = new LinkedHashMap<String, Object>();
        values.putAll(mapValue(schema.get(key)));
        values.putAll(mapValue(media.get(key)));
        return Map.copyOf(values);
    }

    private static Set<GenerationTask.Operation> operations(Object value) {
        var operations = new LinkedHashSet<GenerationTask.Operation>();
        for (var item : strings(value)) {
            try {
                operations.add(GenerationTask.Operation.fromCode(item.toLowerCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
                // 声明中的未知模式不进入可执行能力。
            }
        }
        return Set.copyOf(operations);
    }

    private static void validateSupportedModes(Object value) {
        if (value == null) {
            return;
        }
        if (!(value instanceof List<?>) && !(value instanceof String)) {
            throw schemaInvalid("supportedModes 必须是字符串数组或逗号分隔字符串。");
        }
        if (value instanceof List<?> values) {
            for (var item : values) {
                if (item == null || !StringUtils.hasText(item.toString())) {
                    throw schemaInvalid("supportedModes 不能包含空值。");
                }
            }
        }
        for (var item : strings(value)) {
            try {
                GenerationTask.Operation.fromCode(item.trim().toLowerCase(Locale.ROOT));
            } catch (IllegalArgumentException error) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "ai-model-supported-modes-invalid",
                        "不支持的生成模式：" + item + "。");
            }
        }
    }

    private static Map<String, Map<String, Object>> parameterDefinitions(
            Map<String, Object> schema, String... keys) {
        var definitions = new LinkedHashMap<String, Map<String, Object>>();
        for (var key : keys) {
            var value = schema.get(key);
            if (value == null) {
                continue;
            }
            if (value instanceof Map<?, ?> parameters) {
                for (var entry : parameters.entrySet()) {
                    if (entry.getKey() == null) {
                        throw parameterDefinitionInvalid(key);
                    }
                    var name = entry.getKey().toString().trim();
                    if (name.isEmpty() || !(entry.getValue() instanceof Map<?, ?>)) {
                        throw parameterDefinitionInvalid(name);
                    }
                    addDefinition(definitions, name, mapValue(entry.getValue()));
                }
            } else if (value instanceof List<?> parameters) {
                for (var item : parameters) {
                    if (item instanceof String text && StringUtils.hasText(text)) {
                        addDefinition(definitions, text.trim(), Map.of());
                        continue;
                    }
                    if (!(item instanceof Map<?, ?>)) {
                        throw parameterDefinitionInvalid(key);
                    }
                    var definition = mapValue(item);
                    var name = definition.get("key");
                    if (name == null) {
                        name = definition.get("name");
                    }
                    if (!(name instanceof String text) || !StringUtils.hasText(text)) {
                        throw parameterDefinitionInvalid(key);
                    }
                    addDefinition(definitions, text.trim(), definition);
                }
            } else {
                throw schemaInvalid(key + " 必须是对象或数组。");
            }
        }
        return definitions;
    }

    private static void addDefinition(
            Map<String, Map<String, Object>> definitions,
            String name,
            Map<String, Object> definition) {
        if (definitions.putIfAbsent(name, definition) != null) {
            throw parameterDefinitionInvalid(name);
        }
        validateParameterDefinition(name, definition);
    }

    private static void validateParameterDefinition(
            String name, Map<String, Object> definition) {
        var type = definition.get("type");
        if (type != null && (!(type instanceof String text) || !PARAMETER_TYPES.contains(text))) {
            throw parameterDefinitionInvalid(name);
        }
        var options = parameterOptions(name, definition);
        if ("enum".equals(type) && options.isEmpty()) {
            throw parameterDefinitionInvalid(name);
        }
        var hasMin = definition.containsKey("min");
        var hasMax = definition.containsKey("max");
        var min = numeric(definition.get("min"));
        var max = numeric(definition.get("max"));
        if (hasMin || hasMax) {
            if (min == null || max == null || min.compareTo(max) > 0) {
                throw parameterDefinitionInvalid(name);
            }
            if ("integer".equals(type) && (!isIntegral(min) || !isIntegral(max))) {
                throw parameterDefinitionInvalid(name);
            }
        }
        validateAllowedValues(name, type, definition.get("allowed"));
        if (definition.get("required") != null && !(definition.get("required") instanceof Boolean)) {
            throw parameterDefinitionInvalid(name);
        }
        if (definition.containsKey("default")) {
            validateDefault(name, definition, definition.get("default"));
        }
    }

    private static List<String> parameterOptions(
            String name, Map<String, Object> definition) {
        var raw = definition.get("enum");
        if (raw == null) {
            raw = definition.get("options");
        }
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?>) && !(raw instanceof String)) {
            throw parameterDefinitionInvalid(name);
        }
        var options = strings(raw);
        if (options.isEmpty()) {
            throw parameterDefinitionInvalid(name);
        }
        if (raw instanceof List<?> values) {
            for (var item : values) {
                if (item == null || item instanceof Map<?, ?> || item instanceof List<?>) {
                    throw parameterDefinitionInvalid(name);
                }
            }
        }
        if (new LinkedHashSet<>(options).size() != options.size()) {
            throw parameterDefinitionInvalid(name);
        }
        return options;
    }

    private static void validateDefaults(
            Object rawDefaults, Map<String, Map<String, Object>> definitions) {
        if (rawDefaults == null) {
            return;
        }
        if (!(rawDefaults instanceof Map<?, ?> defaults)) {
            throw schemaInvalid("defaults 必须是对象。");
        }
        for (var entry : defaults.entrySet()) {
            if (entry.getKey() == null) {
                throw defaultInvalid("");
            }
            var name = entry.getKey().toString().trim();
            var definition = definitions.get(name);
            if (name.isEmpty() || definition == null) {
                throw defaultInvalid(name);
            }
            validateDefault(name, definition, entry.getValue());
        }
    }

    // 允许值用于表达区间之外仍然合法的特殊值，例如智能时长的 -1。
    private static void validateAllowedValues(String name, Object type, Object raw) {
        if (raw == null) {
            return;
        }
        if (!(raw instanceof List<?> values) || values.isEmpty()) {
            throw parameterDefinitionInvalid(name);
        }
        var seen = new LinkedHashSet<String>();
        for (var item : values) {
            if (item == null || item instanceof Map<?, ?> || item instanceof List<?>) {
                throw parameterDefinitionInvalid(name);
            }
            if (!(item instanceof Number) && !(item instanceof CharSequence)) {
                throw parameterDefinitionInvalid(name);
            }
            if ("integer".equals(type)) {
                var amount = numericValue(item);
                if (amount == null || !isIntegral(amount)) {
                    throw parameterDefinitionInvalid(name);
                }
            }
            if (!seen.add(item.toString().trim())) {
                throw parameterDefinitionInvalid(name);
            }
        }
    }

    // 命中声明允许值时跳过区间校验，类型校验仍在调用方完成。
    private static boolean isAllowed(Map<String, Object> definition, Object value) {
        if (value == null || !(definition.get("allowed") instanceof List<?> values)) {
            return false;
        }
        for (var item : values) {
            if (value instanceof Number number) {
                var amount = numericValue(item);
                if (amount != null
                        && new BigDecimal(number.toString()).compareTo(amount) == 0) {
                    return true;
                }
            } else if (item != null && value.toString().trim().equals(item.toString().trim())) {
                return true;
            }
        }
        return false;
    }

    private static BigDecimal numericValue(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return new BigDecimal(value.toString().trim());
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static void validateDefault(
            String name, Map<String, Object> definition, Object value) {
        if (value == null) {
            throw defaultInvalid(name);
        }
        var type = definition.get("type");
        var options = parameterOptions(name, definition);
        if (!options.isEmpty() && !options.contains(value.toString().trim())) {
            throw defaultInvalid(name);
        }
        if ("integer".equals(type)) {
            if (!(value instanceof Number number) || !isIntegral(number)) {
                throw defaultInvalid(name);
            }
        } else if ("number".equals(type) && !(value instanceof Number)) {
            throw defaultInvalid(name);
        } else if ("string".equals(type) && !(value instanceof CharSequence)) {
            throw defaultInvalid(name);
        } else if ("boolean".equals(type) && !(value instanceof Boolean)) {
            throw defaultInvalid(name);
        } else if ("array".equals(type) && !(value instanceof List<?>)) {
            throw defaultInvalid(name);
        } else if ("object".equals(type) && !(value instanceof Map<?, ?>)) {
            throw defaultInvalid(name);
        }
        if (value instanceof Number number) {
            if (isAllowed(definition, number)) {
                return;
            }
            var min = numeric(definition.get("min"));
            var max = numeric(definition.get("max"));
            var resolved = new BigDecimal(number.toString());
            if ((min != null && resolved.compareTo(min) < 0)
                    || (max != null && resolved.compareTo(max) > 0)) {
                throw defaultInvalid(name);
            }
        }
    }

    private static void validateLimits(Object rawLimits) {
        if (rawLimits == null) {
            return;
        }
        if (!(rawLimits instanceof Map<?, ?> limits)) {
            throw schemaInvalid("limits 必须是对象。");
        }
        for (var entry : limits.entrySet()) {
            if (entry.getKey() == null) {
                throw limitsInvalid("");
            }
            var name = entry.getKey().toString().trim();
            if (!(entry.getValue() instanceof Map<?, ?>)) {
                throw limitsInvalid(name);
            }
            var limit = mapValue(entry.getValue());
            var hasMin = limit.containsKey("min");
            var hasMax = limit.containsKey("max");
            var min = numeric(limit.get("min"));
            var max = numeric(limit.get("max"));
            if (hasMin || hasMax) {
                if (min == null || max == null || min.compareTo(max) > 0) {
                    throw limitsInvalid(name);
                }
                if ("referenceCount".equals(name)
                        && (!isIntegral(min) || !isIntegral(max)
                                || min.signum() < 0)) {
                    throw limitsInvalid(name);
                }
            } else if ("referenceCount".equals(name)) {
                throw limitsInvalid(name);
            }
        }
    }

    private static void requireVideoParameter(
            Map<String, Map<String, Object>> definitions, String name) {
        var definition = definitions.get(name);
        if (definition == null) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "ai-model-parameter-definition-invalid",
                    "视频能力必须声明 " + name + " 参数。");
        }
        if ("resolution".equals(name) && parameterOptions(name, definition).isEmpty()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "ai-model-parameter-definition-invalid",
                    "视频能力必须为 resolution 声明可选档位。");
        }
        if ("duration".equals(name) && !definition.containsKey("min")) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "ai-model-parameter-definition-invalid",
                    "视频能力必须为 duration 声明最低时长。");
        }
    }

    private static BigDecimal numeric(Object value) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof Number number)) {
            return null;
        }
        try {
            return new BigDecimal(number.toString());
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static ApiException schemaInvalid(String message) {
        return new ApiException(
                HttpStatus.BAD_REQUEST, "ai-model-parameter-schema-invalid", message);
    }

    private static ApiException parameterDefinitionInvalid(String name) {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "ai-model-parameter-definition-invalid",
                "参数 " + name + " 的定义无效。");
    }

    private static ApiException defaultInvalid(String name) {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "ai-model-parameter-default-invalid",
                "参数 " + name + " 的默认值无效。");
    }

    private static ApiException limitsInvalid(String name) {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "ai-model-parameter-limits-invalid",
                "限制 " + name + " 的定义无效。");
    }

    private static ApiException mediaTypeInvalid(String value) {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "ai-model-media-type-invalid",
                "不支持的媒体类型：" + value + "。");
    }

    private static List<String> stringList(Object value) {
        return strings(value).stream().map(item -> item.trim()).toList();
    }

    private static List<String> strings(Object value) {
        var result = new ArrayList<String>();
        if (value instanceof List<?> values) {
            for (var item : values) {
                if (item != null && StringUtils.hasText(item.toString())) {
                    result.add(item.toString().trim());
                }
            }
        } else if (value instanceof String text && StringUtils.hasText(text)) {
            for (var item : text.split(",")) {
                if (StringUtils.hasText(item)) {
                    result.add(item.trim());
                }
            }
        }
        return List.copyOf(result);
    }

    private static Map<String, Object> mapValue(Object value) {
        if (!(value instanceof Map<?, ?> values)) {
            return Map.of();
        }
        var result = new LinkedHashMap<String, Object>();
        values.forEach((key, item) -> result.put(String.valueOf(key), item));
        return Map.copyOf(result);
    }

    private static int intValue(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private static double doubleValue(Object value, double fallback) {
        return value instanceof Number number ? number.doubleValue() : fallback;
    }
}
