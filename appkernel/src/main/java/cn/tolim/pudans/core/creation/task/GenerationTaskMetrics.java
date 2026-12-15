package cn.tolim.pudans.core.creation.task;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import java.util.concurrent.atomic.AtomicLong;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class GenerationTaskMetrics {

    private final MeterRegistry registry;

    private final AtomicLong active = new AtomicLong();

    private final AtomicLong concurrency = new AtomicLong(1);

    private final AtomicLong queueDepth = new AtomicLong();

    private final AtomicLong delayedRetryDepth = new AtomicLong();

    @PostConstruct
    public void registerGauges() {
        Gauge.builder("generation.tasks.active", active, AtomicLong::doubleValue)
                .register(registry);
        Gauge.builder("generation.tasks.concurrency", concurrency, AtomicLong::doubleValue)
                .register(registry);
        Gauge.builder("generation.tasks.queue.depth", queueDepth, AtomicLong::doubleValue)
                .register(registry);
        Gauge.builder("generation.tasks.retry.delayed", delayedRetryDepth, AtomicLong::doubleValue)
                .register(registry);
    }

    public void active(long value) {
        active.set(Math.max(0, value));
    }

    public void concurrency(int value) {
        concurrency.set(Math.max(1, value));
    }

    public void channelBusy() {
        Counter.builder("generation.channel.busy").register(registry).increment();
    }

    public void queueDepth(long value) {
        queueDepth.set(Math.max(0, value));
    }

    public void delayedRetryDepth(long value) {
        delayedRetryDepth.set(Math.max(0, value));
    }
}
