package cn.tolim.pudans.core.creation.task;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.ReactiveSubscription;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.ReactiveRedisMessageListenerContainer;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class AiEventStreamsTest {

    @Mock
    ReactiveStringRedisTemplate redisTemplate;

    @Mock
    ReactiveRedisMessageListenerContainer listenerContainer;

    private AiEventStreams streams;

    @BeforeEach
    void setUp() {
        streams = new AiEventStreams(redisTemplate, listenerContainer);
    }

    @Test
    void sharesOnePubSubSubscriptionAcrossLiveSubscribers() {
        var envelope = "{\"streamId\":\"run-1\",\"eventId\":\"1-0\",\"payload\":\"{}\"}";
        @SuppressWarnings("unchecked")
        var message = (ReactiveSubscription.Message<String, String>)
                mock(ReactiveSubscription.Message.class);
        when(message.getMessage()).thenReturn(envelope);
        Sinks.Many<ReactiveSubscription.Message<String, String>> source =
                Sinks.many().multicast().directBestEffort();
        when(listenerContainer.receive(any(ChannelTopic[].class))).thenReturn(source.asFlux());

        StepVerifier.create(Flux.merge(streams.live().take(1), streams.live().take(1)))
                .then(() -> source.tryEmitNext(message))
                .expectNextCount(2)
                .verifyComplete();

        verify(listenerContainer, times(1)).receive(any(ChannelTopic[].class));
    }
}
