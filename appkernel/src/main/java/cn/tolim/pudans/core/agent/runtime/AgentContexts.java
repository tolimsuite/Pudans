package cn.tolim.pudans.core.agent.runtime;

import cn.tolim.pudans.contract.agent.dto.AgentSessionContextPart;
import cn.tolim.pudans.contract.agent.dto.AgentSessionContextView;
import cn.tolim.pudans.contract.ai.AiModel;
import cn.tolim.pudans.core.ai.AiModels;
import cn.tolim.pudans.core.ai.AiSupport;
import cn.tolim.pudans.core.ai.quota.AiPricing;
import cn.tolim.pudans.core.ai.quota.AiUsageRecords;
import cn.tolim.pudans.infra.contract.utils.JsonUtils;
import cn.tolim.pudans.infra.exception.ApiException;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentMessageRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRunEntity;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRunRepository;
import cn.tolim.pudans.infra.r2dbc.agent.AgentRuntimeStore;
import cn.tolim.pudans.infra.r2dbc.agent.AgentSessionEntity;
import cn.tolim.pudans.infra.utils.RequestIdentity;
import com.fasterxml.jackson.core.type.TypeReference;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatModelStreamingEvent;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Mono;

@Slf4j
@Service
@RequiredArgsConstructor
public class AgentContexts {

    private static final String COMPLETED = "completed";

    private static final String SUMMARY = "summary";

    private static final String SYSTEM = "system";

    private static final int MAX_HISTORY_MESSAGES = 200;

    private static final int MAX_COMPACTION_MESSAGES = 200;

    private static final int MIN_COMPACTION_MESSAGES = 6;

    private static final int TOOL_DECLARATION_TOKENS = 120;

    private static final int FALLBACK_HISTORY_TOKEN_BUDGET = 8_000;

    private static final double HISTORY_BUDGET_RATIO = 0.5;

    private static final double COMPACTION_TRIGGER_RATIO = 0.8;

    private static final double COMPACTION_KEEP_RATIO = 0.35;

    private static final List<String> ACTIVE_STATUSES =
            List.of("queued", "running", "waiting_approval");

    private static final String COMPACTION_PROMPT =
            "请将以下对话压缩为一段中文摘要。必须保留任务目标、用户约束与偏好、已确认的决策、"
                    + "关键文件与路径、报错与修复、未完成事项；删除寒暄与重复内容；不超过 1200 字。";

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};

    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};

    private final AgentSessions sessions;

    private final AgentMessageRepository messages;

    private final AgentRunRepository runs;

    private final AgentRuntimeStore records;

    private final AiModels models;

    private final AgentModelRouteResolver routes;

    private final AgentChatModelFactory modelFactory;

    private final AgentRunEvents events;

    private final AiUsageRecords usageRecords;

    private Clock clock = Clock.systemUTC();

    public Mono<AgentSessionContextView> view(RequestIdentity identity, UUID sessionId) {
        return sessions.require(identity, sessionId).flatMap(this::view);
    }

    public Mono<AgentSessionContextView> compact(RequestIdentity identity, UUID sessionId) {
        return sessions.require(identity, sessionId)
                .flatMap(session -> runs.existsBySessionIdAndStatusIn(sessionId, ACTIVE_STATUSES)
                        .flatMap(active -> active
                                ? Mono.error(new ApiException(
                                        HttpStatus.CONFLICT,
                                        "agent-session-running",
                                        "会话正在运行，暂时不能压缩上下文。"))
                                : context(sessionId, null).flatMap(loaded -> latestCompletedRun(sessionId)
                                        .flatMap(run -> model(session, run)
                                                .flatMap(found -> found
                                                        .map(value -> compact(session, run, value, loaded))
                                                        .orElseGet(() -> Mono.error(new ApiException(
                                                                HttpStatus.CONFLICT,
                                                                "agent-context-model-missing",
                                                                "会话模型不存在，无法压缩上下文。"))))))));
    }

    public Mono<List<ChatMessage>> compactIfNeeded(AgentRunContext context, AgentModelRoute route) {
        return context(context.sessionId(), context.runId()).flatMap(loaded -> {
            var history = historyTexts(loaded);
            var contextWindow = route.model().contextWindow();
            var total = estimateInput(context, loaded, history);
            var shouldCompact = contextWindow != null
                    && contextWindow > 0
                    && total >= contextWindow * COMPACTION_TRIGGER_RATIO
                    && history.size() >= MIN_COMPACTION_MESSAGES;
            if (!shouldCompact) {
                return Mono.just(historyMessages(loaded, history, route));
            }
            return Mono.defer(() -> compact(
                                    context.ownerId(),
                                    context.workspaceId(),
                                    context.sessionId(),
                                    context.runId(),
                                    route,
                                    loaded,
                                    history)
                            .then(context(context.sessionId(), context.runId()))
                            .map(reloaded -> historyMessages(reloaded, historyTexts(reloaded), route)))
                    .onErrorResume(error -> {
                        log.warn(
                                "Agent 上下文压缩失败，回退到历史裁剪：session={}",
                                context.sessionId(),
                                error);
                        return Mono.just(historyMessages(loaded, history, route));
                    });
        });
    }

    private Mono<AgentSessionContextView> view(AgentSessionEntity session) {
        return context(session.getId(), null).flatMap(loaded -> latestCompletedRun(session.getId())
                .flatMap(run -> model(session, run)
                        .flatMap(found -> usedTokens(run, loaded)
                                .map(used -> view(session, run, found.orElse(null), loaded, used)))));
    }

    private Mono<AgentSessionContextView> compact(
            AgentSessionEntity session, AgentRunEntity run, AiModel model, LoadedContext loaded) {
        return routes
                .resolve(session.getWorkspaceId(), model.id())
                .flatMap(route -> compact(
                                session.getOwnerId(),
                                session.getWorkspaceId(),
                                session.getId(),
                                run.getId(),
                                route,
                                loaded,
                                historyTexts(loaded))
                        .then(view(session)));
    }

    private Mono<LoadedContext> context(UUID sessionId, UUID excludeRunId) {
        return messages
                .findBySessionIdAndRoleOrderByCreatedAtDesc(sessionId, SYSTEM)
                .filter(AgentContexts::isSummary)
                .next()
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(summary -> messages
                        .findBySessionIdOrderByCreatedAtDesc(
                                sessionId, PageRequest.of(0, MAX_HISTORY_MESSAGES))
                        .filter(message -> excludeRunId == null
                                || !excludeRunId.equals(message.getRunId())
                                || isSummary(message))
                        .collectList()
                        .flatMap(this::excludeRejectedInputs)
                        .map(items -> new LoadedContext(summary.orElse(null), items)));
    }

    // 被风控拒绝的用户输入不再回放，避免同一会话的后续请求持续失败。
    private Mono<List<AgentMessageEntity>> excludeRejectedInputs(List<AgentMessageEntity> messages) {
        var runIds = messages.stream()
                .filter(message -> "user".equals(message.getRole()))
                .map(AgentMessageEntity::getRunId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (runIds.isEmpty()) {
            return Mono.just(messages);
        }
        return runs.findAllById(runIds)
                .filter(run -> AgentRunFailures.sensitiveInput(run.getErrorCode(), run.getErrorMessage()))
                .map(AgentRunEntity::getId)
                .collect(Collectors.toSet())
                .map(rejected -> messages.stream()
                        .filter(message -> !"user".equals(message.getRole())
                                || message.getRunId() == null
                                || !rejected.contains(message.getRunId()))
                        .toList());
    }

    private Mono<AgentRunEntity> latestCompletedRun(UUID sessionId) {
        return runs.findFirstBySessionIdAndStatusOrderByFinishedAtDesc(sessionId, COMPLETED)
                .switchIfEmpty(Mono.just(new AgentRunEntity()));
    }

    private Mono<Optional<AiModel>> model(AgentSessionEntity session, AgentRunEntity run) {
        var modelId = run.getModelId() == null ? session.getDefaultModelId() : run.getModelId();
        if (modelId == null) {
            return Mono.just(Optional.empty());
        }
        return models.get(modelId)
                .map(Optional::of)
                .onErrorResume(error -> Mono.just(Optional.empty()));
    }

    private Mono<Long> usedTokens(AgentRunEntity run, LoadedContext loaded) {
        var estimated = estimatedTokens(loaded, run);
        if (run.getOutputMessageId() == null) {
            return Mono.just(estimated);
        }
        return messages
                .findById(run.getOutputMessageId())
                .map(this::inputTokens)
                .filter(value -> value > 0)
                .defaultIfEmpty(estimated);
    }

    private AgentSessionContextView view(
            AgentSessionEntity session,
            AgentRunEntity run,
            AiModel model,
            LoadedContext loaded,
            long usedTokens) {
        var history = historyTexts(loaded);
        var summaryTokens = summaryTokens(loaded.summary());
        var historyTokens = history.stream().mapToInt(HistoryText::textTokens).sum();
        var attachmentTokens = history.stream().mapToInt(HistoryText::attachmentTokens).sum();
        var attachmentItems = history.stream().mapToInt(HistoryText::attachmentItems).sum();
        var toolIds = toolIds(run);
        var parts = List.of(
                new AgentSessionContextPart(
                        "system", estimateTokens(DefaultAgentRuntime.SYSTEM_PROMPT), 1),
                new AgentSessionContextPart(SUMMARY, summaryTokens, loaded.summary() == null ? 0 : 1),
                new AgentSessionContextPart("history", historyTokens, history.size()),
                new AgentSessionContextPart(
                        "tools", (long) toolIds.size() * TOOL_DECLARATION_TOKENS, toolIds.size()),
                new AgentSessionContextPart("attachments", attachmentTokens, attachmentItems));
        var contextWindow = model == null ? null : model.contextWindow();
        var ratio = contextWindow == null || contextWindow <= 0
                ? null
                : (double) usedTokens / contextWindow;
        return new AgentSessionContextView(
                model == null ? null : model.id(),
                model == null ? null : model.displayName(),
                contextWindow,
                usedTokens,
                ratio,
                run.getId(),
                parts);
    }

    private Mono<Void> compact(
            String ownerId,
            String workspaceId,
            UUID sessionId,
            UUID runId,
            AgentModelRoute route,
            LoadedContext loaded,
            List<HistoryText> history) {
        var contextWindow = route.model().contextWindow();
        if (contextWindow == null || contextWindow <= 0) {
            return Mono.error(new ApiException(
                    HttpStatus.CONFLICT,
                    "agent-context-window-missing",
                    "当前会话模型未声明上下文窗口，无法压缩上下文。"));
        }
        var keepBudget = Math.max(1, (int) (contextWindow * COMPACTION_KEEP_RATIO));
        var old = new ArrayList<HistoryText>();
        var kept = new ArrayList<HistoryText>();
        var remaining = keepBudget;
        for (var item : history) {
            var cost = item.tokens();
            if (kept.isEmpty() || remaining - cost >= 0) {
                kept.add(item);
                remaining -= cost;
            } else {
                old.add(item);
            }
        }
        if (old.size() < MIN_COMPACTION_MESSAGES) {
            return Mono.empty();
        }
        return summary(route, old)
                .flatMap(generated -> persistSummary(
                        ownerId, workspaceId, sessionId, route, runId, old, generated));
    }

    private Mono<GeneratedSummary> summary(AgentModelRoute route, List<HistoryText> old) {
        var conversation = new StringBuilder();
        for (var item : old.reversed()) {
            conversation.append(item.role()).append("：").append(item.fullText()).append("\n\n");
        }
        var request = ChatRequest.builder()
                .messages(List.of(
                        SystemMessage.from(COMPACTION_PROMPT),
                        UserMessage.from(conversation.toString())))
                .build();
        StreamingChatModel model = modelFactory.create(route);
        return JdkFlowAdapter.flowPublisherToFlux(model.chat(request))
                .collectList()
                .flatMap(events -> {
                    var partial = new StringBuilder();
                    ChatResponse complete = null;
                    for (ChatModelStreamingEvent event : events) {
                        if (event instanceof PartialResponse response) {
                            partial.append(response.text());
                        }
                        if (event instanceof CompleteResponse response) {
                            complete = response.chatResponse();
                        }
                    }
                    var text = complete != null
                                    && complete.aiMessage() != null
                                    && StringUtils.hasText(complete.aiMessage().text())
                            ? complete.aiMessage().text()
                            : partial.toString();
                    if (!StringUtils.hasText(text)) {
                        return Mono.error(new ApiException(
                                HttpStatus.BAD_GATEWAY,
                                "agent-compaction-empty",
                                "上下文摘要模型没有返回内容。"));
                    }
                    var summaryText = text.trim();
                    if (summaryText.length() > 1_200) {
                        summaryText = summaryText.substring(0, 1_200);
                    }
                    return Mono.just(new GeneratedSummary(
                            summaryText, usageMap(complete), tokenUsage(complete)));
                });
    }

    private Mono<Void> persistSummary(
            String ownerId,
            String workspaceId,
            UUID sessionId,
            AgentModelRoute route,
            UUID runId,
            List<HistoryText> old,
            GeneratedSummary generated) {
        var now = now();
        var compaction = new LinkedHashMap<String, Object>();
        compaction.put("coversUpToMessageId", old.getFirst().messageId());
        compaction.put(
                "messageIds",
                old.reversed().stream()
                        .map(HistoryText::messageId)
                        .limit(MAX_COMPACTION_MESSAGES)
                        .toList());
        compaction.put("tokensBefore", old.stream().mapToInt(HistoryText::tokens).sum());
        compaction.put("tokensAfter", estimateTokens(generated.text()));
        compaction.put("modelId", route.model().id().toString());
        compaction.put("createdAt", now.toInstant().toString());
        var content = new LinkedHashMap<String, Object>();
        content.put("type", SUMMARY);
        content.put("text", generated.text());
        content.put("compaction", compaction);
        return records
                .insertMessage(AgentMessageEntity.systemSummary(
                        sessionId, runId, content, generated.usage(), now))
                .flatMap(saved -> recordCompactionUsage(
                        ownerId, workspaceId, route, runId, generated, saved.getId())
                        .thenReturn(saved))
                .flatMap(saved -> runId == null
                        ? Mono.<Void>empty()
                        : events.publish(
                                runId,
                                sessionId,
                                AgentRunEvents.CONTEXT_COMPACTED,
                                Map.of(
                                        "summaryMessageId", saved.getId(),
                                        "messageIds", old.reversed().stream().map(HistoryText::messageId).toList(),
                                        "tokensBefore", compaction.get("tokensBefore"),
                                        "tokensAfter", compaction.get("tokensAfter"),
                                        "modelId", route.model().id())))
                .then();
    }

    private Mono<Void> recordCompactionUsage(
            String ownerId,
            String workspaceId,
            AgentModelRoute route,
            UUID runId,
            GeneratedSummary generated,
            UUID summaryMessageId) {
        if (generated.tokens() == null) {
            return Mono.empty();
        }
        var context = new AiUsageRecords.UsageContext(
                ownerId,
                workspaceId,
                runId,
                null,
                null,
                route.model().id(),
                route.channel().id(),
                null,
                now().toInstant(),
                AiSupport.SETTLED,
                "agent-compaction:" + summaryMessageId);
        return usageRecords
                .recordTokens(context, generated.tokens())
                .onErrorResume(error -> {
                    log.warn("记录上下文压缩用量失败：summary={}", summaryMessageId, error);
                    return Mono.empty();
                })
                .then();
    }

    private static List<ChatMessage> historyMessages(
            LoadedContext loaded,
            List<HistoryText> history,
            AgentModelRoute route) {
        var result = new ArrayList<ChatMessage>();
        if (loaded.summary() != null) {
            result.add(SystemMessage.from(
                    "以下是此前对话的压缩摘要：\n" + summaryText(loaded.summary())));
        }
        result.addAll(selectHistory(history, historyTokenBudget(route)));
        return List.copyOf(result);
    }

    private static List<HistoryText> historyTexts(LoadedContext loaded) {
        return messagesAfterSummary(loaded).stream()
                .map(AgentContexts::historyText)
                .flatMap(Optional::stream)
                .toList();
    }

    private static List<AgentMessageEntity> messagesAfterSummary(LoadedContext loaded) {
        var summary = loaded.summary();
        if (summary == null) {
            return loaded.messages();
        }
        var boundary = compactionValue(summary, "coversUpToMessageId");
        for (var index = 0; index < loaded.messages().size(); index++) {
            if (boundary != null && boundary.equals(loaded.messages().get(index).getId().toString())) {
                return loaded.messages().subList(0, index);
            }
        }
        return loaded.messages().stream()
                .filter(message -> summary.getCreatedAt() != null
                        && message.getCreatedAt() != null
                        && message.getCreatedAt().isAfter(summary.getCreatedAt()))
                .toList();
    }

    private static Optional<HistoryText> historyText(AgentMessageEntity message) {
        if (!"user".equals(message.getRole()) && !"assistant".equals(message.getRole())) {
            return Optional.empty();
        }
        var content = message.toContract().content();
        if (content == null) {
            return Optional.empty();
        }
        var text = content.get("text") instanceof String value && StringUtils.hasText(value)
                ? value
                : "";
        var attachments = attachmentText(content.get("attachments"));
        if (!StringUtils.hasText(text) && !StringUtils.hasText(attachments.text())) {
            return Optional.empty();
        }
        return Optional.of(new HistoryText(
                message.getId().toString(),
                message.getRole(),
                text,
                attachments.text(),
                attachments.count()));
    }

    private static AttachmentText attachmentText(Object raw) {
        if (!(raw instanceof List<?> items)) {
            return new AttachmentText("", 0);
        }
        var text = new StringBuilder();
        var count = 0;
        for (var item : items) {
            if (item instanceof Map<?, ?> map
                    && map.get("text") instanceof String value
                    && StringUtils.hasText(value)) {
                var name = map.get("name") instanceof String nameValue && StringUtils.hasText(nameValue)
                        ? nameValue
                        : "附件";
                text.append("\n\n--- 附件「").append(name).append("」---\n").append(value);
                count++;
            }
        }
        return new AttachmentText(text.toString(), count);
    }

    private static List<ChatMessage> selectHistory(List<HistoryText> newestFirst, int tokenBudget) {
        var selected = new ArrayList<ChatMessage>();
        var remaining = tokenBudget;
        for (var item : newestFirst) {
            var cost = item.tokens();
            if (remaining - cost < 0 && !selected.isEmpty()) {
                break;
            }
            selected.add(historyMessage(item));
            remaining -= cost;
        }
        Collections.reverse(selected);
        return List.copyOf(selected);
    }

    private static ChatMessage historyMessage(HistoryText item) {
        return "user".equals(item.role())
                ? UserMessage.from(item.fullText())
                : AiMessage.from(item.fullText());
    }

    private static int historyTokenBudget(AgentModelRoute route) {
        var contextWindow = route.model().contextWindow();
        if (contextWindow == null || contextWindow <= 0) {
            return FALLBACK_HISTORY_TOKEN_BUDGET;
        }
        return Math.max(1, (int) (contextWindow * HISTORY_BUDGET_RATIO));
    }

    private static long estimateInput(
            AgentRunContext context, LoadedContext loaded, List<HistoryText> history) {
        var summaryTokens = summaryTokens(loaded.summary());
        var historyTokens = history.stream().mapToInt(HistoryText::textTokens).sum();
        var attachmentTokens = context.attachments().stream()
                .filter(attachment -> !attachment.image())
                .mapToInt(attachment -> estimateTokens(attachment.text()))
                .sum();
        return estimateTokens(DefaultAgentRuntime.SYSTEM_PROMPT)
                + summaryTokens
                + historyTokens
                + attachmentTokens
                + estimateTokens(context.prompt())
                + (long) context.toolIds().size() * TOOL_DECLARATION_TOKENS;
    }

    private static long estimatedTokens(LoadedContext loaded, AgentRunEntity run) {
        return estimateTokens(DefaultAgentRuntime.SYSTEM_PROMPT)
                + summaryTokens(loaded.summary())
                + historyTexts(loaded).stream().mapToInt(HistoryText::tokens).sum()
                + (long) toolIds(run).size() * TOOL_DECLARATION_TOKENS;
    }

    private static int summaryTokens(AgentMessageEntity summary) {
        return summary == null ? 0 : estimateTokens(summaryText(summary));
    }

    private static String summaryText(AgentMessageEntity summary) {
        var content = summary.toContract().content();
        return content != null && content.get("text") instanceof String text
                ? text
                : "";
    }

    private static String compactionValue(AgentMessageEntity summary, String key) {
        var content = summary.toContract().content();
        if (content == null || !(content.get("compaction") instanceof Map<?, ?> compaction)) {
            return null;
        }
        return compaction.get(key) instanceof String value ? value : null;
    }

    private static List<String> toolIds(AgentRunEntity run) {
        if (!StringUtils.hasText(run.getToolIdsJson())) {
            return List.of();
        }
        try {
            return JsonUtils.jsonToObject(run.getToolIdsJson(), STRING_LIST);
        } catch (RuntimeException error) {
            return List.of();
        }
    }

    private long inputTokens(AgentMessageEntity message) {
        if (!StringUtils.hasText(message.getUsageJson())) {
            return 0;
        }
        try {
            var usage = JsonUtils.jsonToObject(message.getUsageJson(), OBJECT);
            return usage.get("inputTokens") instanceof Number number ? number.longValue() : 0;
        } catch (RuntimeException error) {
            return 0;
        }
    }

    private static Map<String, Object> usageMap(ChatResponse response) {
        if (response == null || response.tokenUsage() == null) {
            return Map.of();
        }
        var usage = response.tokenUsage();
        return Map.of(
                "inputTokens", value(usage.inputTokenCount()),
                "outputTokens", value(usage.outputTokenCount()),
                "totalTokens", value(usage.totalTokenCount()));
    }

    private static int value(Integer value) {
        return value == null ? 0 : Math.max(0, value);
    }

    private static AiPricing.TokenUsage tokenUsage(ChatResponse response) {
        if (response == null || response.tokenUsage() == null) {
            return null;
        }
        var usage = response.tokenUsage();
        return new AiPricing.TokenUsage(
                BigDecimal.valueOf(value(usage.inputTokenCount())),
                BigDecimal.ZERO,
                BigDecimal.valueOf(value(usage.outputTokenCount())));
    }

    private static int estimateTokens(String text) {
        return StringUtils.hasText(text) ? Math.max(1, (text.length() + 1) / 2) : 0;
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    private record LoadedContext(AgentMessageEntity summary, List<AgentMessageEntity> messages) {}

    private record HistoryText(
            String messageId, String role, String text, String attachmentText, int attachmentItems) {
        String fullText() {
            return text + attachmentText;
        }

        int tokens() {
            return estimateTokens(fullText());
        }

        int textTokens() {
            return estimateTokens(text);
        }

        int attachmentTokens() {
            return estimateTokens(attachmentText);
        }
    }

    private static boolean isSummary(AgentMessageEntity message) {
        try {
            var content = message.toContract().content();
            return content != null && SUMMARY.equals(content.get("type"));
        } catch (RuntimeException error) {
            return false;
        }
    }

    private record AttachmentText(String text, int count) {}

    private record GeneratedSummary(String text, Map<String, Object> usage, AiPricing.TokenUsage tokens) {}
}
