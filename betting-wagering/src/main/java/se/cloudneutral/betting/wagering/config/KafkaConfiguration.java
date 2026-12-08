package se.cloudneutral.betting.wagering.config;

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

import se.cloudneutral.betting.api.event.BetPlacementEvent;
import se.cloudneutral.betting.api.event.TopicNames;
import se.cloudneutral.betting.core.kafka.KafkaErrorHandlingConfiguration;
import se.cloudneutral.betting.wagering.saga.PlacementReplies;

@EnableKafkaStreams
@Configuration
@Import(KafkaErrorHandlingConfiguration.class)
public class KafkaConfiguration {
    /**
     * How far apart the two participant replies may arrive and still be paired. A pair that can't be
     * joined is left to the saga reaper (deadline app.saga.placement-deadline, longer than this).
     */
    public static final JoinWindows REPLY_WINDOW =
            JoinWindows.ofTimeDifferenceAndGrace(Duration.ofMinutes(4), Duration.ofMinutes(2));

    private final Logger logger = LoggerFactory.getLogger(getClass());

    /**
     * Prefix for all topic names (empty for the demo, 'it_' for integration tests).
     */
    @Value("${app.kafka.topic-prefix:}")
    private String topicPrefix;

    private String topic(String name) {
        return topicPrefix + name;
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

    @Bean
    public NewTopic walletPlacementTopic() {
        return TopicBuilder.name(topic(TopicNames.WALLET_PLACEMENT))
                .partitions(3)
                .compact()
                .build();
    }

    @Bean
    public NewTopic bettingPlacementTopic() {
        return TopicBuilder.name(topic(TopicNames.CUSTOMER_PLACEMENT))
                .partitions(3)
                .compact()
                .build();
    }

    @Bean
    public NewTopic placementRepliesTopic() {
        return TopicBuilder.name(topic(TopicNames.PLACEMENT_REPLIES))
                .partitions(3)
                .build();
    }

    @Bean
    public NewTopic walletSettlementTopic() {
        return TopicBuilder.name(topic(TopicNames.WALLET_SETTLEMENT))
                .partitions(3)
                .compact()
                .build();
    }

    /**
     * A pure join. It pairs the wallet's and the customer service's replies to the same
     * placement and forwards the pair; it has no side effects. The decision is committed, and
     * written to the outbox, by the listener on the replies topic.
     */
    @Bean
    public KStream<String, BetPlacementEvent> betPlacementStream(StreamsBuilder builder) {
        JacksonJsonSerde<BetPlacementEvent> placementSerde = new JacksonJsonSerde<>(BetPlacementEvent.class);
        JacksonJsonSerde<PlacementReplies> repliesSerde = new JacksonJsonSerde<>(PlacementReplies.class);

        KStream<String, BetPlacementEvent> walletStream = builder
                .stream(topic(TopicNames.WALLET_PLACEMENT), Consumed.with(Serdes.String(), placementSerde));

        walletStream.join(
                        builder.stream(topic(TopicNames.CUSTOMER_PLACEMENT), Consumed.with(Serdes.String(), placementSerde)),
                        PlacementReplies::new,
                        REPLY_WINDOW,
                        StreamJoined.with(Serdes.String(), placementSerde, placementSerde))
                .peek((key, value) -> logger.debug("Placement replies joined - key: {} payload: {}", key, value))
                .to(topic(TopicNames.PLACEMENT_REPLIES), Produced.with(Serdes.String(), repliesSerde));

        return walletStream;
    }
}
