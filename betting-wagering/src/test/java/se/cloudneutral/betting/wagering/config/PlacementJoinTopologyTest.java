package se.cloudneutral.betting.wagering.config;

import java.lang.reflect.Field;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.serializer.JacksonJsonSerde;
import org.springframework.test.util.ReflectionTestUtils;

import se.cloudneutral.betting.api.event.BetPlacementEvent;
import se.cloudneutral.betting.api.event.EventType;
import se.cloudneutral.betting.api.event.TopicNames;
import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.wagering.saga.PlacementReplies;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The placement join, without a broker. The join only pairs the two replies; pairs that can't be
 * joined are left to the saga reaper.
 */
@Tag("unit")
class PlacementJoinTopologyTest {
    private static final Instant T0 = Instant.parse("2026-03-15T12:00:00Z");

    private TopologyTestDriver driver;

    private TestInputTopic<String, BetPlacementEvent> wallet;

    private TestInputTopic<String, BetPlacementEvent> customer;

    private TestOutputTopic<String, PlacementReplies> replies;

    @BeforeEach
    void setUp() {
        KafkaConfiguration configuration = new KafkaConfiguration();
        ReflectionTestUtils.setField(configuration, "topicPrefix", "");
        StreamsBuilder builder = new StreamsBuilder();
        configuration.betPlacementStream(builder);

        Properties props = new Properties();
        props.put(StreamsConfig.APPLICATION_ID_CONFIG, "placement-join-test");
        props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");
        driver = new TopologyTestDriver(builder.build(), props, T0);

        JacksonJsonSerde<BetPlacementEvent> eventSerde = new JacksonJsonSerde<>(BetPlacementEvent.class);
        JacksonJsonSerde<PlacementReplies> repliesSerde = new JacksonJsonSerde<>(PlacementReplies.class);
        wallet = driver.createInputTopic(TopicNames.WALLET_PLACEMENT, new StringSerializer(), eventSerde.serializer());
        customer = driver.createInputTopic(TopicNames.CUSTOMER_PLACEMENT, new StringSerializer(),
                eventSerde.serializer());
        replies = driver.createOutputTopic(TopicNames.PLACEMENT_REPLIES, new StringDeserializer(),
                repliesSerde.deserializer());
    }

    @AfterEach
    void tearDown() {
        driver.close();
    }

    private static BetPlacementEvent reply(UUID betId, Status status, String origin) {
        BetPlacementJourney journey = new BetPlacementJourney();
        journey.setEventId(betId);
        journey.setEntityId(betId);
        journey.setStatus(status);
        journey.setOrigin(origin);
        return new BetPlacementEvent(betId, EventType.INSERT, journey);
    }

    @Test
    void repliesInsideTheWindowArePairedOnce() {
        UUID betId = UUID.randomUUID();

        wallet.pipeInput(betId.toString(), reply(betId, Status.APPROVED, "wallet-service"), T0);
        customer.pipeInput(betId.toString(), reply(betId, Status.REJECTED, "customer-service"),
                T0.plus(Duration.ofMinutes(3)));

        List<KeyValue<String, PlacementReplies>> out = replies.readKeyValuesToList();
        assertThat(out).hasSize(1);
        assertThat(out.getFirst().key).isEqualTo(betId.toString());
        assertThat(out.getFirst().value.wallet().getPayload().getStatus()).isEqualTo(Status.APPROVED);
        assertThat(out.getFirst().value.customer().getPayload().getStatus()).isEqualTo(Status.REJECTED);
    }

    @Test
    void repliesOutsideTheWindowAreNotPaired() {
        UUID betId = UUID.randomUUID();

        wallet.pipeInput(betId.toString(), reply(betId, Status.APPROVED, "wallet-service"), T0);
        customer.pipeInput(betId.toString(), reply(betId, Status.APPROVED, "customer-service"),
                T0.plus(Duration.ofMinutes(5)));

        // No pair; the saga reaper rolls the placement back after its 7-minute deadline
        assertThat(replies.isEmpty()).isTrue();
    }

    @Test
    void aLateReplyAfterTheJoinRetentionIsNotPaired() {
        UUID betId = UUID.randomUUID();
        UUID other = UUID.randomUUID();

        wallet.pipeInput(betId.toString(), reply(betId, Status.APPROVED, "wallet-service"), T0);
        // Stream time moves on (another key) past the join store's retention: 4 min before + 4 min after
        // + 2 min grace = 10 min, so the first reply has expired
        wallet.pipeInput(other.toString(), reply(other, Status.APPROVED, "wallet-service"),
                T0.plus(Duration.ofMinutes(15)));
        // In the window by timestamp, but arriving after the other reply expired
        customer.pipeInput(betId.toString(), reply(betId, Status.APPROVED, "customer-service"),
                T0.plus(Duration.ofMinutes(1)));

        assertThat(replies.isEmpty()).isTrue();
    }

    @Test
    void theTopologyHasNoServiceDependencies() {
        // The joiner must not touch the database: the decision is taken by the listener
        List<String> fieldTypes = Arrays.stream(KafkaConfiguration.class.getDeclaredFields())
                .map(Field::getType)
                .map(Class::getName)
                .toList();
        assertThat(fieldTypes).noneMatch(type -> type.contains(".service."));
    }
}
