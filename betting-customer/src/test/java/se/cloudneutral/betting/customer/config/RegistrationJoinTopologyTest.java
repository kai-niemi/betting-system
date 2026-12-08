package se.cloudneutral.betting.customer.config;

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

import se.cloudneutral.betting.api.event.EventType;
import se.cloudneutral.betting.api.event.RegistrationEvent;
import se.cloudneutral.betting.api.event.TopicNames;
import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.customer.saga.RegistrationReplies;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The registration join, without a broker. The join only pairs the two replies; pairs that can't be
 * joined are left to the saga reaper.
 */
@Tag("unit")
class RegistrationJoinTopologyTest {
    private static final Instant T0 = Instant.parse("2026-03-15T12:00:00Z");

    private TopologyTestDriver driver;

    private TestInputTopic<String, RegistrationEvent> wallet;

    private TestInputTopic<String, RegistrationEvent> customer; // wagering replies

    private TestOutputTopic<String, RegistrationReplies> replies;

    @BeforeEach
    void setUp() {
        KafkaConfiguration configuration = new KafkaConfiguration();
        ReflectionTestUtils.setField(configuration, "topicPrefix", "");
        StreamsBuilder builder = new StreamsBuilder();
        configuration.registrationStream(builder);

        Properties props = new Properties();
        props.put(StreamsConfig.APPLICATION_ID_CONFIG, "registration-join-test");
        props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");
        driver = new TopologyTestDriver(builder.build(), props, T0);

        JacksonJsonSerde<RegistrationEvent> eventSerde = new JacksonJsonSerde<>(RegistrationEvent.class);
        JacksonJsonSerde<RegistrationReplies> repliesSerde = new JacksonJsonSerde<>(RegistrationReplies.class);
        wallet = driver.createInputTopic(TopicNames.WALLET_REGISTRATION, new StringSerializer(),
                eventSerde.serializer());
        customer = driver.createInputTopic(TopicNames.WAGERING_REGISTRATION, new StringSerializer(),
                eventSerde.serializer());
        replies = driver.createOutputTopic(TopicNames.REGISTRATION_REPLIES, new StringDeserializer(),
                repliesSerde.deserializer());
    }

    @AfterEach
    void tearDown() {
        driver.close();
    }

    private static RegistrationEvent reply(UUID customerId, Status status, String origin) {
        RegistrationJourney journey = new RegistrationJourney();
        journey.setEventId(customerId);
        journey.setEntityId(customerId);
        journey.setStatus(status);
        journey.setOrigin(origin);
        return new RegistrationEvent(customerId, EventType.INSERT, journey);
    }

    @Test
    void repliesInsideTheWindowArePairedOnce() {
        UUID customerId = UUID.randomUUID();

        wallet.pipeInput(customerId.toString(), reply(customerId, Status.APPROVED, "wallet-service"), T0);
        customer.pipeInput(customerId.toString(), reply(customerId, Status.REJECTED, "betting-wagering"),
                T0.plus(Duration.ofMinutes(3)));

        List<KeyValue<String, RegistrationReplies>> out = replies.readKeyValuesToList();
        assertThat(out).hasSize(1);
        assertThat(out.getFirst().key).isEqualTo(customerId.toString());
        assertThat(out.getFirst().value.wallet().getPayload().getStatus()).isEqualTo(Status.APPROVED);
        assertThat(out.getFirst().value.wagering().getPayload().getStatus()).isEqualTo(Status.REJECTED);
    }

    @Test
    void repliesOutsideTheWindowAreNotPaired() {
        UUID customerId = UUID.randomUUID();

        wallet.pipeInput(customerId.toString(), reply(customerId, Status.APPROVED, "wallet-service"), T0);
        customer.pipeInput(customerId.toString(), reply(customerId, Status.APPROVED, "betting-wagering"),
                T0.plus(Duration.ofMinutes(5)));

        // No pair; the saga reaper rolls the registration back after its 7-minute deadline
        assertThat(replies.isEmpty()).isTrue();
    }

    @Test
    void aLateReplyAfterTheJoinRetentionIsNotPaired() {
        UUID customerId = UUID.randomUUID();
        UUID other = UUID.randomUUID();

        wallet.pipeInput(customerId.toString(), reply(customerId, Status.APPROVED, "wallet-service"), T0);
        // Stream time moves on (another key) past the join store's retention: 4 min before + 4 min after
        // + 2 min grace = 10 min, so the first reply has expired
        wallet.pipeInput(other.toString(), reply(other, Status.APPROVED, "wallet-service"),
                T0.plus(Duration.ofMinutes(15)));
        // In the window by timestamp, but arriving after the other reply expired
        customer.pipeInput(customerId.toString(), reply(customerId, Status.APPROVED, "betting-wagering"),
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
