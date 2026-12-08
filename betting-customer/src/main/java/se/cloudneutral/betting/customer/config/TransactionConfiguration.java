package se.cloudneutral.betting.customer.config;

import javax.sql.DataSource;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import se.cloudneutral.betting.core.aspect.AdvisorOrder;
import se.cloudneutral.betting.core.aspect.OutboxAspect;
import se.cloudneutral.betting.core.aspect.TransactionAttributesAspect;
import se.cloudneutral.betting.core.idempotency.IdempotencyConfiguration;
import se.cloudneutral.betting.core.outbox.OutboxJdbcRepository;
import se.cloudneutral.betting.core.outbox.OutboxRepository;
import se.cloudneutral.betting.core.saga.SagaJdbcRepository;
import se.cloudneutral.betting.core.saga.SagaRepository;

@Configuration
@EnableTransactionManagement(
        order = AdvisorOrder.TRANSACTION_BOUNDARY_ADVISOR,
        proxyTargetClass = true
)
@Import(IdempotencyConfiguration.class)
public class TransactionConfiguration {
    @Bean
    public OutboxRepository outboxRepository() {
        return new OutboxJdbcRepository();
    }

    @Bean
    public SagaRepository sagaRepository(DataSource dataSource) {
        return new SagaJdbcRepository(dataSource);
    }

    @Bean
    public OutboxAspect outboxAspect() {
        return new OutboxAspect(outboxRepository());
    }

    @Bean
    public TransactionAttributesAspect transactionAttributesAspect(DataSource dataSource) {
        return new TransactionAttributesAspect(dataSource);
    }
}

