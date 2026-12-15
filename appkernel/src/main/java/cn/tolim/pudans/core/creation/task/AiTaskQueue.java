package cn.tolim.pudans.core.creation.task;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.RedisStreamCommands.XAddOptions;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Slf4j
@Component
public class AiTaskQueue {

    private static final long TASK_MAX_LENGTH = 50_000;

    private static final long DEAD_MAX_LENGTH = 10_000;

    private static final Duration DEAD_TTL = Duration.ofDays(7);

    private static final Duration ENQUEUED_TTL = Duration.ofMinutes(10);

    private static final RedisScript<Long> DEPTH_SCRIPT = RedisScript.of("""
            local pending = 0
            local ok, result = pcall(redis.call, 'XPENDING', KEYS[1], ARGV[1])
            if ok and result then
              pending = tonumber(result[1]) or 0
            end
            local lag = 0
            local okGroups, groups = pcall(redis.call, 'XINFO', 'GROUPS', KEYS[1])
            if not okGroups or not groups then
              groups = {}
            end
            for _, group in ipairs(groups) do
              local name = nil
              local groupLag = nil
              local index = 1
              while index < #group do
                if group[index] == 'name' then
                  name = group[index + 1]
                elseif group[index] == 'lag' then
                  groupLag = group[index + 1]
                end
                index = index + 2
              end
              if name == ARGV[1] and groupLag then
                lag = tonumber(groupLag) or 0
              end
            end
            return pending + lag
            """, Long.class);

    private final ReactiveStringRedisTemplate redisTemplate;

    public AiTaskQueue(ReactiveStringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public record Message(String recordId, UUID taskId) {}

    // 创建消费组；组已存在时按正常启动处理。
    public Mono<Void> ensureGroup() {
        return redisTemplate
                .opsForStream()
                .createGroup(
                        GenerationTaskKeys.TASK_QUEUE,
                        ReadOffset.from("0-0"),
                        GenerationTaskKeys.TASK_GROUP)
                .onErrorResume(AiTaskQueue::isBusyGroup, ignored -> Mono.empty())
                .then();
    }

    // 任务标识是唯一消息内容，业务事实以 PostgreSQL 为准。
    public Mono<String> enqueue(UUID taskId, String reason) {
        var content = new LinkedHashMap<String, String>();
        content.put("taskId", taskId.toString());
        content.put("reason", reason == null ? "created" : reason);
        content.put("enqueuedAt", Instant.now().toString());
        return redisTemplate
                .opsForStream()
                .add(
                        GenerationTaskKeys.TASK_QUEUE,
                        content,
                        XAddOptions.maxlen(TASK_MAX_LENGTH).approximateTrimming(true))
                .flatMap(record -> redisTemplate
                        .opsForValue()
                        .set(GenerationTaskKeys.enqueued(taskId), record.getValue(), ENQUEUED_TTL)
                        .thenReturn(record.getValue()));
    }

    // 标记任务当前已有未消费消息，恢复扫描据此避免周期性重复入队。
    public Mono<Boolean> enqueued(UUID taskId) {
        return redisTemplate.hasKey(GenerationTaskKeys.enqueued(taskId)).defaultIfEmpty(false);
    }

    // 阻塞读取由 Redis 负责，线程不执行阻塞 I/O。
    public Flux<Message> read(String consumerName, int count, Duration blockTimeout) {
        return redisTemplate
                .opsForStream()
                .read(
                        Consumer.from(GenerationTaskKeys.TASK_GROUP, consumerName),
                        StreamReadOptions.empty().count(count).block(blockTimeout),
                        StreamOffset.create(GenerationTaskKeys.TASK_QUEUE, ReadOffset.lastConsumed()))
                .map(this::toMessage)
                .concatMap(message -> clearEnqueued(message.taskId()).thenReturn(message));
    }

    public Mono<Void> acknowledge(String recordId, UUID taskId) {
        return ackRecord(recordId).then(clearEnqueued(taskId));
    }

    private Mono<Void> ackRecord(String recordId) {
        return redisTemplate
                .opsForStream()
                .acknowledge(
                        GenerationTaskKeys.TASK_QUEUE,
                        GenerationTaskKeys.TASK_GROUP,
                        recordId)
                .then();
    }

    private Mono<Void> clearEnqueued(UUID taskId) {
        if (taskId == null) {
            return Mono.empty();
        }
        return redisTemplate.delete(GenerationTaskKeys.enqueued(taskId)).then();
    }

    // 死信保留原消息定位信息，随后确认主队列消息。
    public Mono<Void> deadLetter(String recordId, UUID taskId, String reason) {
        var content = new LinkedHashMap<String, String>();
        content.put("taskId", taskId == null ? "" : taskId.toString());
        content.put("queueRecordId", recordId);
        content.put("reason", reason == null ? "unknown" : reason);
        content.put("failedAt", Instant.now().toString());
        return redisTemplate
                .opsForStream()
                .add(
                        GenerationTaskKeys.TASK_DEAD_QUEUE,
                        content,
                        XAddOptions.maxlen(DEAD_MAX_LENGTH).approximateTrimming(true))
                .flatMap(ignored -> redisTemplate.expire(GenerationTaskKeys.TASK_DEAD_QUEUE, DEAD_TTL))
                .then(ackRecord(recordId))
                .then(clearEnqueued(taskId));
    }

    // XCLAIM 重新分配超时 pending 消息，语义与 XAUTOCLAIM 一致。
    public Flux<Message> autoClaim(String consumerName, Duration minIdle, int count) {
        return redisTemplate
                .opsForStream()
                .pending(
                        GenerationTaskKeys.TASK_QUEUE,
                        GenerationTaskKeys.TASK_GROUP,
                        Range.unbounded(),
                        count)
                .flatMapMany(pending -> {
                    var ids = pending.stream()
                            .filter(message -> message.getElapsedTimeSinceLastDelivery().compareTo(minIdle) >= 0)
                            .map(message -> message.getId())
                            .toArray(RecordId[]::new);
                    if (ids.length == 0) {
                        return Flux.empty();
                    }
                    return redisTemplate
                            .opsForStream()
                            .claim(
                                    GenerationTaskKeys.TASK_QUEUE,
                                    GenerationTaskKeys.TASK_GROUP,
                                    consumerName,
                                    minIdle,
                                    ids)
                            .map(this::toMessage)
                            .concatMap(message -> clearEnqueued(message.taskId()).thenReturn(message));
                });
    }

    // 队列深度包含待投递与已投递未确认消息，避免 XLEN 把已确认历史算作积压。
    public Mono<Long> depth() {
        return redisTemplate
                .execute(
                        DEPTH_SCRIPT,
                        List.of(GenerationTaskKeys.TASK_QUEUE),
                        List.of(GenerationTaskKeys.TASK_GROUP))
                .next()
                .defaultIfEmpty(0L);
    }

    // 容忍无效旧消息，由消费者转入死信。
    private Message toMessage(MapRecord<String, Object, Object> record) {
        var value = record.getValue();
        UUID taskId = null;
        var text = stringValue(value.get("taskId"));
        if (text != null && !text.isBlank()) {
            try {
                taskId = UUID.fromString(text);
            } catch (IllegalArgumentException error) {
                log.warn("AI 任务消息包含无效任务标识：{}", record.getId().getValue());
            }
        }
        return new Message(record.getId().getValue(), taskId);
    }

    private static String stringValue(Object value) {
        return value == null ? null : value.toString();
    }

    private static boolean isBusyGroup(Throwable error) {
        return hasMessage(error, "BUSYGROUP");
    }

    private static boolean hasMessage(Throwable error, String text) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current.getMessage() != null && current.getMessage().contains(text)) {
                return true;
            }
        }
        return false;
    }
}
