package cn.tolim.pudans.core.creation.task;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class GenerationTaskMetricsTest {

    @Test
    void exposesWorkerAndChannelPressureMetrics() {
        var registry = new SimpleMeterRegistry();
        var metrics = new GenerationTaskMetrics(registry);
        metrics.registerGauges();

        metrics.active(3);
        metrics.concurrency(8);
        metrics.channelBusy();
        metrics.queueDepth(5);
        metrics.delayedRetryDepth(2);

        assertThat(registry.get("generation.tasks.active").gauge().value()).isEqualTo(3);
        assertThat(registry.get("generation.tasks.concurrency").gauge().value()).isEqualTo(8);
        assertThat(registry.get("generation.channel.busy").counter().count()).isEqualTo(1);
        assertThat(registry.get("generation.tasks.queue.depth").gauge().value()).isEqualTo(5);
        assertThat(registry.get("generation.tasks.retry.delayed").gauge().value()).isEqualTo(2);
    }
}
