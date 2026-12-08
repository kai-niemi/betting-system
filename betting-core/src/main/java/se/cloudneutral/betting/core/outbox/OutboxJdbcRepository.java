package se.cloudneutral.betting.core.outbox;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import jakarta.annotation.PostConstruct;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import se.cloudneutral.betting.core.annotation.TransactionMandatory;
import se.cloudneutral.betting.core.annotation.TransactionRequired;

@Repository
public class OutboxJdbcRepository implements OutboxRepository {
    private final Logger logger = LoggerFactory.getLogger(getClass());

    @Autowired
    private DataSource dataSource;

    @Autowired
    private ObjectMapper objectMapper;

    private JdbcTemplate jdbcTemplate;

    @PostConstruct
    public void init() {
        this.jdbcTemplate = new JdbcTemplate(dataSource);
    }

    @Override
    @TransactionRequired
    public void deleteAllInBatch() {
        jdbcTemplate.execute("delete from outbox where 1=1");
    }

    @Override
    @TransactionMandatory
    public void writeEvent(Object event, String aggregateType) {
        try {
            String json = objectMapper.writer().writeValueAsString(event);

            logger.debug("Writing outbox event: {}", json);

            jdbcTemplate.update(
                    "UPSERT INTO outbox (aggregate_type,payload) VALUES (?,?)",
                    ps -> {
                        ps.setString(1, aggregateType);
                        ps.setObject(2, json);
                    });
        } catch (JacksonException e) {
            throw new RuntimeException("Error serializing outbox JSON payload", e);
        }
    }
}
