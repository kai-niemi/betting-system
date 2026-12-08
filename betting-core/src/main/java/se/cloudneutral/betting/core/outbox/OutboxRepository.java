package se.cloudneutral.betting.core.outbox;

public interface OutboxRepository {
    void writeEvent(Object event, String aggregateType);

    void deleteAllInBatch();
}
