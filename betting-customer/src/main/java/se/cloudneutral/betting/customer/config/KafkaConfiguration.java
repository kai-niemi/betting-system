package se.cloudneutral.betting.customer.config;

import java.time.Duration;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.errors.StreamsUncaughtExceptionHandler;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.JoinWindows;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.kstream.StreamJoined;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.annotation.EnableKafkaStreams;
import org.springframework.kafka.config.StreamsBuilderFactoryBeanConfigurer;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.support.serializer.JacksonJsonSerde;

import se.cloudneutral.betting.api.event.RegistrationEvent;
import se.cloudneutral.betting.api.event.TopicNames;
import se.cloudneutral.betting.core.kafka.KafkaErrorHandlingConfiguration;
import se.cloudneutral.betting.customer.saga.RegistrationReplies;

@EnableKafkaStreams
@Configuration
@Import(KafkaErrorHandlingConfiguration.class)
public class KafkaConfiguration {
    private final Logger logger = LoggerFactory.getLogger(getClass());

    /**
     * Prefix for all topic names (empty for the demo, 'it_' for integration tests).
     */
    @Value("${app.kafka.topic-prefix:}")
    private String topicPrefix;

    private String topic(String name) {
        return topicPrefix + name;
    }

    @Bean
    public NewTopic registrationTopic() {
        return TopicBuilder.name(topic(TopicNames.REGISTRATION)).partitions(3).compact().build();
    }

    @Bean
    public NewTopic walletRegistrationTopic() {
        return TopicBuilder.name(topic(TopicNames.WALLET_REGISTRATION)).partitions(3).compact().build();
    }

    @Bean
    public NewTopic bettingRegistrationTopic() {
        return TopicBuilder.name(topic(TopicNames.WAGERING_REGISTRATION)).partitions(3).compact().build();
    }

    @Bean
    public NewTopic registrationRepliesTopic() {
        return TopicBuilder.name(topic(TopicNames.REGISTRATION_REPLIES)).partitions(3).build();
    }

    /**
     * A failing stream thread is replaced instead of shutting the client down. Records that
     * can't be deserialized are skipped by LogAndContinueExceptionHandler, configured in
     * application.yml (spring.kafka.streams.properties), because the factory bean's
     * configuration is already built when configurers run.
     */
    @Bean
    public StreamsBuilderFactoryBeanConfigurer streamsFailureHandling() {
        return factoryBean -> {
            factoryBean.setStreamsUncaughtExceptionHandler(ex -> {
                logger.error("Kafka Streams thread failed, replacing it", ex);
                return StreamsUncaughtExceptionHandler.StreamThreadExceptionResponse.REPLACE_THREAD;
            });
        };
    }

    /**
     * A pure join. It pairs the wallet's and wagering's replies to the same registration and
     * forwards the pair; it has no side effects. The decision is committed, and written to the
     * outbox, by the listener on the replies topic. Pairs that can't be joined are left to the
     * saga reaper (deadline app.saga.registration-deadline, longer than the window).
     */
    @Bean
    public KStream<String, RegistrationEvent> registrationStream(StreamsBuilder builder) {
        JacksonJsonSerde<RegistrationEvent> registrationSerde = new JacksonJsonSerde<>(RegistrationEvent.class);
        JacksonJsonSerde<RegistrationReplies> repliesSerde = new JacksonJsonSerde<>(RegistrationReplies.class);

        KStream<String, RegistrationEvent> walletStream
                = builder.stream(topic(TopicNames.WALLET_REGISTRATION),
                Consumed.with(Serdes.String(), registrationSerde));

        walletStream.join(
                        builder.stream(topic(TopicNames.WAGERING_REGISTRATION),
                                Consumed.with(Serdes.String(), registrationSerde)),
                        RegistrationReplies::new,
                        JoinWindows.ofTimeDifferenceAndGrace(Duration.ofMinutes(4), Duration.ofMinutes(2)),
                        StreamJoined.with(Serdes.String(), registrationSerde, registrationSerde))
                .peek((key, value) -> logger.debug("Registration replies joined - key: {} payload: {}", key, value))
                .to(topic(TopicNames.REGISTRATION_REPLIES), Produced.with(Serdes.String(), repliesSerde));

        return walletStream;
    }
}
