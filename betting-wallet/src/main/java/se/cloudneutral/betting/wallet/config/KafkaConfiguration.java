package se.cloudneutral.betting.wallet.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.annotation.EnableKafka;

import se.cloudneutral.betting.core.kafka.KafkaErrorHandlingConfiguration;

@Configuration
@EnableKafka
@Import(KafkaErrorHandlingConfiguration.class)
public class KafkaConfiguration {
}
