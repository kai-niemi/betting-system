# Betting Core

Infrastructure shared by the three services. Each service imports the configuration it needs.

- `annotation` and `aspect`: `@TransactionBoundary` (opens the transaction, sets its attributes and
  retries SQLSTATE 40001), `@TransactionMandatory` and `@OutboxOperation`, which
  writes a method's return value to the outbox in the caller's transaction.
- `outbox`: `OutboxRepository`, the single place where saga events are written. A changefeed per
  aggregate type publishes them to Kafka.
- `saga`: the coordinators' saga table (state, deadline, compare-and-set transitions).
- `idempotency`: `Idempotency-Key` handling for the HTTP endpoints that start a journey. Records expire
  through row-level TTL.
- `kafka`: the listener error handler that sends unprocessable records to `<topic>.DLT`.
- `jpa` and `util`: entity base classes, request fingerprints and random demo data.

The test jar holds the shared integration-test support (`@IntegrationTest`, schema and web test bases).
