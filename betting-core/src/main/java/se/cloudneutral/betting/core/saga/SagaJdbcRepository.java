package se.cloudneutral.betting.core.saga;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import se.cloudneutral.betting.core.annotation.TransactionMandatory;
import se.cloudneutral.betting.core.annotation.TransactionRequired;

public class SagaJdbcRepository implements SagaRepository {
    private static final RowMapper<Saga> MAPPER = (rs, rowNum) -> new Saga(
            rs.getObject("id", UUID.class),
            rs.getString("type"),
            rs.getString("state"),
            rs.getInt("attempts"),
            rs.getTimestamp("deadline").toInstant());

    private final NamedParameterJdbcTemplate jdbc;

    public SagaJdbcRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    private static Timestamp ts(Instant instant) {
        return Timestamp.from(instant);
    }

    @Override
    @TransactionMandatory
    public void start(UUID id, String type, String state, Instant deadline, Instant now) {
        jdbc.update("INSERT INTO saga (id, type, state, attempts, deadline, created_at, updated_at) "
                    + "VALUES (:id, :type, :state, 0, :deadline, :now, :now)",
                new MapSqlParameterSource()
                        .addValue("id", id)
                        .addValue("type", type)
                        .addValue("state", state)
                        .addValue("deadline", ts(deadline))
                        .addValue("now", ts(now)));
    }

    @Override
    @TransactionMandatory
    public boolean transition(UUID id, String type, Collection<String> from, String to, Instant now) {
        return jdbc.update("UPDATE saga SET state = :to, updated_at = :now "
                           + "WHERE id = :id AND type = :type AND state IN (:from)",
                new MapSqlParameterSource()
                        .addValue("id", id)
                        .addValue("type", type)
                        .addValue("from", from)
                        .addValue("to", to)
                        .addValue("now", ts(now))) == 1;
    }

    @Override
    @TransactionMandatory
    public boolean retry(UUID id, String type, String state, int attempts, Instant deadline, Instant now) {
        return jdbc.update("UPDATE saga SET attempts = attempts + 1, deadline = :deadline, updated_at = :now "
                           + "WHERE id = :id AND type = :type AND state = :state AND attempts = :attempts",
                new MapSqlParameterSource()
                        .addValue("id", id)
                        .addValue("type", type)
                        .addValue("state", state)
                        .addValue("attempts", attempts)
                        .addValue("deadline", ts(deadline))
                        .addValue("now", ts(now))) == 1;
    }

    @Override
    @TransactionRequired
    public Optional<Saga> find(UUID id, String type) {
        return jdbc.query("SELECT id, type, state, attempts, deadline FROM saga WHERE id = :id AND type = :type",
                new MapSqlParameterSource().addValue("id", id).addValue("type", type), MAPPER).stream().findFirst();
    }

    @Override
    @TransactionRequired
    public List<Saga> findDue(Collection<String> states, Instant now, int limit) {
        return jdbc.query("SELECT id, type, state, attempts, deadline FROM saga "
                          + "WHERE state IN (:states) AND deadline < :now ORDER BY deadline LIMIT :limit",
                new MapSqlParameterSource()
                        .addValue("states", states)
                        .addValue("now", ts(now))
                        .addValue("limit", limit), MAPPER);
    }
}
