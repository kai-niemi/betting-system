# betting-system

Saga demo: three Spring Boot services coordinate customer journeys (registration, bet placement, bet settlement)
through a transactional outbox, changefeeds to Kafka and Kafka Streams joins, on CockroachDB. No 2PC. README.md has
the journeys and business-rule invariants. DESIGN.md has the patterns.

## Layout

| Module            | Role                                                            | Port | Database   |
|-------------------|-----------------------------------------------------------------|------|------------|
| betting-api       | Shared events, journeys, `Money`, `TopicNames`                  |      |            |
| betting-core      | Transaction and outbox aspects, retry, idempotency, annotations |      |            |
| betting-customer  | Orchestrates registration; spending limits                      | 8090 | `customer` |
| betting-wallet    | Double-entry ledger; participant only                           | 8091 | `wallet`   |
| betting-wagering  | Orchestrates placement and settlement                           | 8092 | `wagering` |
| betting-client    | Spring Shell hypermedia client                                  |      |            |

Stack: Java 21, Spring Boot 4.2, CockroachDB, Kafka and Kafka Streams, Flyway, Maven wrapper, JUnit 5, AssertJ, Mockito,
Awaitility.

## Commands

- Build without tests: `./mvnw -DskipTests package`
- Unit tests: `./mvnw verify`
- Integration tests: `./mvnw -Pit verify` (needs infrastructure up)
- Smoke test: `scripts/smoke-test.sh` against running services (`scripts/run-all.sh`).
  Runs all journeys and checks the README invariants in SQL.
- Infrastructure: `scripts/docker-up.sh` starts CockroachDB (`localhost:26257`) and Kafka (`localhost:9092`) only.
  Services run on the host through `scripts/run-*.sh` with the `docker` profile.
- Reset data and stream state: `scripts/reset-all.sh`
- Use clean after deleting or moving a test; stale classes in target/ keep running.
- Stop the services before ./mvnw clean …; it rewrites the jars they run from.

## Conventions in the code

- Service methods run inside `@TransactionBoundary` (retries SQLSTATE 40001, sets transaction attributes). Methods that
  require an existing transaction use `@TransactionMandatory`. Don't open transactions any other way.
- Saga events are written to the outbox through `@OutboxOperation` / `OutboxRepository` in the same transaction as the
  state change. Never publish to Kafka directly from a service.
- Monetary amounts use `Money`. Note `Money.isPositive()` means `>= 0`.
- Saga listeners are `@KafkaListener` classes in each service's `saga` package. Topic names come from `TopicNames`.
- Participants claim their step in `saga_step` (`INSERT ... ON CONFLICT DO NOTHING`) before any validation or balance
  check, and answer a duplicate with the recorded outcome. Never re-evaluate a recorded step.
- Coordinators change saga state only through the compare-and-set in `SagaRepository.transition`. Zero rows updated
  means duplicate or late: write and publish nothing.
- Message and transaction ids for retried steps are derived (`SagaIds`, `TransferIds`), never random.
- `saga_step` retention: never let REJECTED or COMPENSATED rows expire; they're the only record that a step must not
  book. The customer service's `saga_step` has no TTL at all.
- Spending budgets live in `spending_period`, updated in the step's transaction. No in-memory state in services.
- Isolation (SERIALIZABLE) and auto-commit come from `spring.datasource.hikari` in each `application.yml`, never from
  code. The context tests check the pool's settings.
- `FOR SHARE` (`PESSIMISTIC_READ`) takes no lock under SERIALIZABLE unless `enable_shared_locking_for_serializable` is
  on. Wagering sets it in `connection-init-sql`, and placement relies on it to hold its race; `RaceLockTest` guards it.

## Working rules

1. Tests before fixes. For a suspected bug, write a failing test first. Fix
   only once the test proves it; the test stays as a regression guard.
2. Schema: edit each service's V1__baseline.sql directly (no new versions;
   the demo is reset after schema changes). Wagering's V2__demo_races.sql is
   seed data only, never schema.
3. Test tags: `unit` (no Spring, no I/O), `integration` (compose infrastructure, `it` profile, `*_it` databases, `it_`
   topics). No `Thread.sleep`; use Awaitility. No Testcontainers, no Dockerfiles.
4. Never point integration tests at the default `customer`, `wallet` or `wagering` databases or the unprefixed topics.
   Those belong to the running demo.
5. Keep README.md and DESIGN.md true. If a change affects a documented journey,
   invariant, failure mode or known limitation, update the docs in the same
   commit.
