<!-- TOC -->

* [Design Notes](#design-notes)
    * [Database Mechanisms](#database-mechanisms)
        * [Why SERIALIZABLE](#why-serializable)
* [Saga Coordination](#saga-coordination)
    * [Rules that hold for every journey](#rules-that-hold-for-every-journey)
    * [Journeys](#journeys)
    * [Saga table](#saga-table)
        * [Abandoned payouts](#abandoned-payouts)
    * [Idempotency keys](#idempotency-keys)
    * [Reaper](#reaper)
    * [Listener failures](#listener-failures)
    * [Registration rollback blocked by a wager](#registration-rollback-blocked-by-a-wager)
    * [Recovery horizons](#recovery-horizons)
* [Wallet Service](#wallet-service)
* [Customer Service](#customer-service)
* [Wagering Service](#wagering-service)
* [Design Simplifications](#design-simplifications)
    * [Placement checks run in parallel](#placement-checks-run-in-parallel)
    * [Registration can only be rejected by wagering](#registration-can-only-be-rejected-by-wagering)
* [Appendix: Kafka Topics](#appendix-kafka-topics)

<!-- TOC -->

# Design Notes

This betting system demo is based on a typical lightweight, self-contained and stateless Spring Boot application
architecture. To promote service autonomy, independence and availability, all journeys aka business transactions
are modeled using [Sagas](https://microservices.io/patterns/data/saga.html) using the orchestration method.

A saga replaces a distributed two-phase commit (2PC) with a sequence of local transactions, one per service,
plus a compensating action for each step that has to be undone. It gives up isolation and atomic commit across
services: other journeys can see a saga's intermediate states, and a saga that fails part-way is undone by
compensations rather than rolled back, which is why the compensations exist. The services reach eventual
consistency through asynchronous message exchange. This fits the microservice style, where ACID transactions
are scoped to a bounded context and journeys across services avoid blocking protocols.

The cost is complexity: a journey's state is spread across services, which makes it harder to see and
trace. Saga frameworks exist for larger systems; this demo shows the primitives underneath them, message
passing and local ACID transactions.

All services keep their state in their own database with [ACID](https://en.wikipedia.org/wiki/ACID) local
transactions. The messages between them are journey state transitions, passed through a transactional outbox:
change data capture (CockroachDB changefeeds with [CDC queries](https://www.cockroachlabs.com/docs/stable/cdc-queries))
publishes the outbox to Kafka, and [Kafka Streams joins](https://kafka.apache.org/documentation/streams/) pair the
participants' replies. The outbox makes the state change and its event atomic, and changefeeds publish only 
committed changes, so an event can't be published for a transaction that then rolls back. 
Delivery is at least once.

See [Saga Coordination](#saga-coordination) for how each journey is decided. The
[business invariants](README.md#business-invariants) in the README say what the journeys keep true, and its
[Known Limitations](README.md#known-limitations) say where they fall short.

All three services provide a [REST API](https://roy.gbiv.com/untangled/2008/rest-apis-must-be-hypertext-driven)
using the [HAL+forms](https://rwcbook.github.io/hal-forms/) hypermedia type. Journeys are started through these APIs,
either with HTTP requests (cURL, Postman or similar tools) or through the separate Spring Shell client
(`betting-client`), which also covers the other management tasks.

## Database Mechanisms

The patterns need four things from the database. The demo runs on CockroachDB; the last column shows what
PostgreSQL would use instead.

| Mechanism                  | Used for                                                                                                                                                                 | CockroachDB (the demo)                                                       | PostgreSQL equivalent                                                                                                                                                      |
|----------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Change data capture        | Publishing each service's outbox to Kafka                                                                                                                                | A changefeed per aggregate type, with a CDC query projecting the outbox rows | Logical decoding with Debezium's PostgreSQL connector and its outbox event router; the replication slot holds back WAL while the connector is down, so it needs monitoring |
| Row expiry                 | Outbox events (1 hour), HTTP idempotency records (`expires_at`), the wallet's approved `saga_step` rows (8 days), `spending_period` rows (1 day after their last change) | Row-level TTL (`ttl_expire_after`, `ttl_expiration_expression`)              | A scheduled job (for example `pg_cron`) deleting in batches, with the TTL expressions as `WHERE` clauses; the outbox needs a creation timestamp column                     |
| Computed columns and enums | The outbox's `id` and `aggregate_id` (from the JSON payload), the wallet's `*_unit` display columns; race outcomes, bet types, account types and classes                 | Stored and virtual computed columns; enum types                              | `GENERATED ALWAYS AS (...) STORED` (virtual needs PostgreSQL 18); `concat()` isn't immutable, so use `\|\|`; `CREATE TYPE ... AS ENUM`                                     |
| Serializable isolation     | Every transaction (see [Why SERIALIZABLE](#why-serializable))                                                                                                            | The default; conflicts fail with `40001`, retried by `@TransactionBoundary`  | Set `SERIALIZABLE` explicitly (the default is `READ COMMITTED`); `40001` is retried the same way                                                                           |

### Why SERIALIZABLE

All three services run every transaction at `SERIALIZABLE`, CockroachDB's default, set on the connection pool in
each service's `application.yml` (`spring.datasource.hikari.transaction-isolation`). Read committed would retry less
under contention, but isn't worth it here:

* **Correct by default.** A transaction that reads, decides and then writes stays correct without anyone having to
  spot the write skew. Two places would break under read committed without extra locking:
    * Placement and settlement of the same race. Placement checks that the race is open and inserts a pending bet;
      settlement checks that no placement is in flight and closes the race. Each can miss the other's uncommitted
      write, and the bet is approved on a settled race and never settled.
    * The operator account that registration creates on demand for a new jurisdiction. Two concurrent
      registrations would each create one.

  Under read committed, every new check would need the same review and its own lock.
* **Cheap here.** Contention is low: a race row is written once, at settlement; wallet transfers lock their accounts 
  `FOR UPDATE`, so conflicting transfers mostly queue rather than retry; saga transitions and step claims are single
  statements. The `40001` retries that remain are handled by `@TransactionBoundary`, and CockroachDB resolves deadlocks
  as `40001` too.
* **Locks reduce retries, they don't replace isolation.** Placement reads its race `FOR SHARE` and settlement
  `FOR UPDATE`, so the two wait for each other instead of one of them retrying, while placements on one race don't
  wait for each other. Under SERIALIZABLE, CockroachDB takes shared locks only with
  `enable_shared_locking_for_serializable` on (wagering's `connection-init-sql`), and these locks are best effort:
  if one is lost, SERIALIZABLE still catches the conflict, as a retry.

# Saga Coordination

Each journey has one coordinator: the customer service for registration, the wagering service for
placement and settlement. The wallet only participates.

## Rules that hold for every journey

- **Saga id.** A journey is identified by its entity id: the bet id for placement and settlement, the
  customer id for registration. Participants key their own records on it (`getEntityId()`); event ids
  identify messages.
- **Everything goes through the outbox.** A service never publishes to Kafka directly. It writes the
  event to its `outbox` table in the same transaction as the state change, and a changefeed publishes
  it. A rolled-back transaction publishes nothing.
- **Derived event ids.** A coordinator's decision has the id `nameUUIDFromBytes(sagaId + ":decision")`
  and a payout request `nameUUIDFromBytes(betId + ":settlement")` (`SagaIds`). A retried step
  re-sends the same message, and a decision never overwrites its request row in the outbox, whose key
  is the event id.
- **Compare-and-set.** A coordinator moves its saga with
  `UPDATE saga SET state = ? WHERE id = ? AND type = ? AND state IN (...)`. If no row changes, the
  input was a duplicate or came too late, and nothing is written or published.
- **Participants undo only what they booked**, from their own records: the customer service from
  `saga_step`, the wallet by checking whether the wager or bonus transaction exists. A rollback that
  arrives before or without its request books nothing, and is recorded in `saga_step` so that the
  request is ignored when it comes.
- **Participants decide each step once.** The customer service and the wallet claim a step in their
  `saga_step` table (`INSERT ... ON CONFLICT DO NOTHING`) before doing anything else, in the same
  transaction as the step's effect and its reply. A redelivered request gets the recorded outcome
  (the wallet checks no funds for it); a request after its compensation is ignored (REJECTED). The
  wallet replies to every delivery, the customer service only to the first, and the coordinator ignores
  a second reply. So a lost customer reply isn't produced again, and the placement waits for the
  reaper. Coordinators don't re-send placement or registration requests.
- **A repeated id means the same instructions.** Internal business ids (saga ids, the derived event ids,
  transaction ids) are deduplicated by id alone. The wallet's `TransferService` returns the existing
  transaction for a known id without comparing its legs, and a recorded `saga_step` outcome is replayed
  without comparing the request. A repeated id must therefore carry the same business instructions; the
  services derive ids so that it does, and nothing checks reuse of an id with different instructions.
  Only HTTP idempotency keys are checked that way (a request fingerprint, see
  [Idempotency keys](#idempotency-keys)).
- **`ROLLBACK` is a decision, not a completed compensation.** The coordinator records `ROLLBACK` and
  publishes the decision; each participant compensates on its own when the decision reaches it. The
  coordinator doesn't track compensation acknowledgements, so a saga in `ROLLBACK` doesn't by itself mean
  that the welcome bonus, the wager or the spending credits have been given back.

## Journeys

**Registration** (customer coordinates)

1. `POST /api/customer/registration`: the customer (`PENDING`), its `saga` row (`AWAITING_REPLIES`,
   deadline in 7 minutes) and the request, in one transaction.
2. The wallet opens the accounts and grants the welcome bonus; the wagering service approves, or
   rejects a jurisdiction listed in `app.registration.blocked-jurisdictions`. Each replies through
   its outbox.
3. A Kafka Streams join in the customer service pairs the two replies and forwards the pair to
   `registration-replies`. The join has no side effects.
4. A listener on `registration-replies` decides in one transaction: compare-and-set on the saga,
   customer status, decision to the outbox (`registration` topic).
5. On `ROLLBACK` the wallet reverses the welcome bonus, if it booked one. The accounts stay. The reversal
   can fail while a wager is booked against the bonus; see
   [Registration rollback blocked by a wager](#registration-rollback-blocked-by-a-wager).

**Placement** (wagering coordinates)

1. `POST /api/placement`: the bet (`PENDING`), its `saga` row (`AWAITING_REPLIES`, deadline in
   7 minutes) and the request, in one transaction. A settled or unknown race is refused (409/404).
2. The wallet takes the stake; the customer service takes spending credits. Each replies.
3. A join in the wagering service pairs the replies into `placement-replies`.
4. A listener decides: both approve gives `APPROVED`, both reject `REJECTED`, one of each
   `ROLLBACK`. Compare-and-set, bet status and decision to the outbox (`placement` topic), in one
   transaction.
5. On `ROLLBACK` the wallet reverses the wager if it booked it, and the customer service releases the
   credits if it took them.

**Settlement** (wagering coordinates, no join and no rollback)

1. `POST /api/settlement/{raceId}`: a race that is already settled is refused (409), and so is a race
   with a bet whose placement saga is still `AWAITING_REPLIES` (409, placements in flight; the bulk
   settlement skips it with a warning). A placement started at the same time is waited for and then seen;
   one decided at the same time conflicts under SERIALIZABLE, and the retry sees it (locks: see
   [Why SERIALIZABLE](#why-serializable)). Only bets whose placement was approved are settled, and none can
   be approved afterwards. A losing bet is settled at once: nothing moves, so
   there is no saga and no event. A winning bet gets its payout computed, a `saga` row (`AWAITING_PAYOUT`, deadline
   in 2 minutes) and a payout request with the derived settlement id.
2. The wallet pays it once: the settlement id is the payout's transaction id, so a repeated request
   finds the booked payout in the ledger, before looking at any account, and confirms it again without
   paying (log line `Bet payout already booked, confirmed again`). A payout not yet booked whose
   customer or operator account is unknown gets a `REJECTED` reply; the rejection isn't recorded, so a
   later delivery pays once the account exists. Concurrent deliveries are kept to one booking by the
   conditional insert of the transaction (and `SERIALIZABLE`), not by the ledger lookup.
3. A listener on `wallet-settlement` marks the bet settled (compare-and-set to `PAID`). A `REJECTED`
   reply abandons the payout instead (compare-and-set to `ABANDONED`, one log line); the bet stays
   unsettled. See [Abandoned payouts](#abandoned-payouts).

The race outcome and every payout obligation of the race (the bets' updates, the settlement `saga` rows
and the payout requests in the outbox) are written in one database transaction, however many bets the
race has. The demo makes no claim about how large a race this handles; that hasn't been measured.

## Saga table

Each coordinator has a `saga` table, written in the transaction that starts a journey:

| Column                     | Meaning                                                                                     |
|----------------------------|---------------------------------------------------------------------------------------------|
| `id`, `type`               | Saga id and journey type (primary key; a winning bet has a placement and a settlement saga) |
| `state`                    | See below                                                                                   |
| `attempts`                 | How often a payout request was re-sent                                                      |
| `deadline`                 | When the reaper acts if the saga is still waiting                                           |
| `created_at`, `updated_at` | From the service clock                                                                      |

| Type                    | States                                                      | Deadline                      |
|-------------------------|-------------------------------------------------------------|-------------------------------|
| registration, placement | `AWAITING_REPLIES` → `APPROVED` \| `REJECTED` \| `ROLLBACK` | 7 minutes                     |
| settlement              | `AWAITING_PAYOUT` → `PAID` \| `ABANDONED` (wallet rejected) | 2 minutes per attempt, no cap |

Times come from the injected `Clock`, not from the database. Finished rows are kept.

### Abandoned payouts

The wallet rejects a payout only when it hasn't booked it yet and can't find the customer's account or
that account's operator. A payout it has booked is always confirmed again, whatever the accounts' state.
`ABANDONED` stops the automatic retries: the reaper picks up only `AWAITING_PAYOUT`. `ABANDONED` isn't
final: a confirmation that arrives later still marks the bet settled (`ABANDONED` → `PAID`). Nothing
resumes an abandoned payout automatically, and the demo has no operation for it: recovering one takes
operational intervention outside the application.

A lost confirmation is a different case: the payout stays `AWAITING_PAYOUT`, and the reaper's re-send
recovers it without intervention (see [Recovery horizons](#recovery-horizons)).

Through the supported operations, a payout can't be rejected. Settlement pays only bets whose placement
the wallet approved, and the wallet approved it only after finding both accounts. Accounts are never
deleted while anything refers to them (foreign keys from `transaction_item` and from customer accounts
to their operator), and nothing changes a customer account's `foreign_id` or `operator_id`. A rejection
takes changes made directly in the database, or a payout request for a customer who never placed the
bet, which only test fixtures send.

## Idempotency keys

| Step                                         | Key                                                                                                               | Recorded in                                   |
|----------------------------------------------|-------------------------------------------------------------------------------------------------------------------|-----------------------------------------------|
| Place a bet, register (HTTP)                 | `Idempotency-Key` header                                                                                          | `idempotency_record`                          |
| Wallet wager / reversal                      | Saga id and step name (`placement.wager`); transaction id = saga id / `reversalOf(sagaId)`                        | wallet `saga_step`, `transaction` primary key |
| Wallet accounts and welcome bonus / reversal | Saga id and step name (`registration.accounts`); account looked up by customer id; bonus transaction id = saga id | wallet `saga_step`, `account`, `transaction`  |
| Customer spending credits / release          | Saga id and step name; the credits taken and their period are recorded in the step                                | customer `saga_step`, `spending_period`       |
| Wagering registration check                  | None needed: the answer depends only on the jurisdiction and configuration                                        |                                               |
| Coordinator decisions, payout confirmation   | Compare-and-set on `saga.state`                                                                                   | `saga`                                        |
| Payout                                       | Settlement id = wallet transaction id                                                                             | wallet `transaction` primary key              |

## Reaper

A scheduled job in each coordinator (every 30 seconds) picks up sagas past their deadline and handles
each in its own transaction:

- A placement or registration still waiting for replies is rolled back: compare-and-set to
  `ROLLBACK`, bet or customer updated, decision through the outbox. The participants compensate from
  their own records. This also covers replies that arrive more than 4 minutes apart, which the join
  doesn't pair (window 4 minutes, grace 2 minutes; the deadline is longer).
- A payout without confirmation is sent again with the same id, every 2 minutes, until the wallet
  confirms or rejects it.

The reaper acts only on sagas still waiting (`AWAITING_REPLIES`, `AWAITING_PAYOUT`). It doesn't look at
a saga after its decision, so it doesn't follow up on compensations, and it doesn't touch `ABANDONED`
payouts ([Abandoned payouts](#abandoned-payouts)).

## Listener failures

Saga listeners retry a failing record twice, then publish it to `<topic>.DLT` and count it in the
`saga.dlt.records` metric; the partition moves on. Records that can't be deserialized go to the dead
letter topic at once. The stream joins skip records they can't read, and a failing stream thread is
replaced. What happens to the journey depends on which record was dead-lettered:

| Dead-lettered record                                                          | Recovered by                                                                                                                      |
|-------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------|
| A registration or placement request, a participant reply, or a reply pair     | The reaper: the saga is still `AWAITING_REPLIES`, so it is rolled back at its deadline and participants undo what they booked     |
| A payout request, or the wallet's confirmation                                | The reaper: the saga is still `AWAITING_PAYOUT`, so the request is re-sent and the wallet confirms again without paying again     |
| A `ROLLBACK` decision at a participant (the compensation)                     | Nothing. The saga is already decided, so the reaper ignores it; the record stays on the dead letter topic until someone acts on it |
| A payout the wallet rejected (not a dead letter, but also stuck)              | Nothing automatic; see [Abandoned payouts](#abandoned-payouts)                                                                    |

A compensation can also fail for a business reason and be dead-lettered that way; see
[Registration rollback blocked by a wager](#registration-rollback-blocked-by-a-wager).

**Commits with an unknown outcome.** `@TransactionBoundary` retries only SQLSTATE `40001`, a serialization
failure, after which the transaction is known to have rolled back. SQLSTATE `40003` means the client can't
tell whether the commit took effect; it is not retried there, since the transaction may have committed. The
exception reaches the listener, which runs the step again as a redelivery. Every step is idempotent: if the
first commit succeeded, the re-run finds its `saga_step` row, transaction or saga state and doesn't repeat the
business effect (a wallet step writes its reply again, see [Rules](#rules-that-hold-for-every-journey)); if
it didn't, the step runs as if for the first time. A reaper pass that fails the same way tries again on its
next run, and an HTTP client gets an error and resends with its `Idempotency-Key`. The tests show that
redelivery after a commit and after a rollback each give one business effect. The tests do not reproduce a
real ambiguous commit. Recovery from an ambiguous commit is argued from the code, not demonstrated through
failure injection.

## Registration rollback blocked by a wager

A registration's rollback can fail because another saga has temporarily taken the funds its reversal needs.

- **A pending customer gets no approved placement.** The customer service approves a placement only for an
  approved customer, checked in the transaction that claims the step, and an approved registration is final
  (both decision paths move a registration only out of `AWAITING_REPLIES`).
- **The wallet can still book the wager.** The wallet checks only the balance, not the registration, so it 
  can book a wager against the welcome bonus while the registration is pending. 
  If the wallet processes a placement while the bonus is available, it can book the wager. If the customer
  service processes the placement while registration is still pending, it rejects it.
- **The two rollbacks aren't ordered.** They come from different coordinators, on different topics and keys;
  the wallet handles them in separate listeners, and no transaction or lock connects them.
- **Bonus reversal can fail while the wager is outstanding.** Reversing the bonus while the wager is
  booked would take the customer's balance below zero, which `Account.addAmount` refuses (a check constraint
  backs it up). The whole transaction rolls back: the step stays `DONE`/`APPROVED`, no reversal and no ledger
  items are written, and no balance changes. The ledger stays balanced and no customer balance goes negative.
- **The wager's rollback restores the funds, nothing more.** It reverses the wager but doesn't touch the
  registration step, so the bonus reversal is still outstanding. Delivering the registration rollback again
  then completes it, once; further deliveries of either rollback change nothing.

**What was tested.** A diagnostic run, not part of the test suite, called the wallet's processors directly
against its database, with their transaction boundaries but without Kafka. It showed the failed reversal
rolling back entirely, the ledger invariants holding after every step (each transaction balanced, no negative
customer balance, every balance equal to its last item's `running_balance + amount`), the wager's rollback
restoring the balance, a second delivery of the same registration rollback completing the reversal, and later
deliveries of both rollbacks changing nothing. It didn't run the race end to end.

**What is read from the source only.** In the running system the listener retries the failing record twice,
200 ms apart. If the retries are exhausted, the record is published to `registration.DLT`
([Listener failures](#listener-failures)). Nothing retries it after that: the reaper ignores decided sagas,
and the wager's rollback doesn't resume it. The customer stays `ROLLBACK` and keeps the bonus until
compensation succeeds. The demo has no dead-letter replay; re-publishing the record after the wager's
rollback is operational intervention outside the application. This recovery path has not been demonstrated
through Kafka.

## Recovery horizons

Each mechanism remembers for a different length of time:

| Mechanism                                   | Kept for                                                                                                                                       |
|---------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------|
| Participant deduplication (`saga_step`)     | Customer service: forever. Wallet: rejected and compensated steps forever, approved steps 8 days (the booked transaction then says the same) |
| Financial deduplication (transaction ids)   | Forever (ledger rows never expire)                                                                                                             |
| Coordinator state (`saga`)                  | Forever (finished rows are kept)                                                                                                               |
| HTTP idempotency (`idempotency_record`)     | 24 hours (`app.idempotency.retention`)                                                                                                         |
| Outbox rows                                 | 1 hour                                                                                                                                         |
| Changefeeds                                 | Resume from their checkpoint within the garbage-collection window; a recreated changefeed can't recover events whose history is gone        |
| Kafka records                               | Compacted topics keep the latest record per key; the others (`placement`, `settlement`, the reply-pair topics) use the broker's retention     |

Durable participant state doesn't make messages recoverable forever. It stops a duplicate or late message
from booking twice; it can't bring back a message that is gone from Kafka and the outbox. Such a message
is replaced only where a coordinator sends it again (payouts) or the reaper decides without it
(registration, placement).

**Demonstration: a lost payout confirmation.** scripts/demo-lost-confirmation.sh shows recovery by re-sending against 
the running demo: the confirmation is skipped with a consumer-group offset reset, the reaper re-sends the payout 
request with the same settlement id, and the wallet confirms without paying again. See [Lose a payout confirmation](DEMO.md#lose-a-payout-confirmation)
for how to run it.

# Wallet Service

The service uses the following entity model for double-entry bookkeeping of monetary transaction history.

[V1__baseline.sql](betting-wallet/src/main/resources/db/migration/V1__baseline.sql)

- **account**  - Accounts with a stored balance, updated by every transfer while the account row is locked
- **transaction**  - Balanced multi-legged monetary transactions
- **transaction_item** - Association table between transaction and account representing a leg. Its
  `running_balance` is the account balance before the leg is applied, so the balance after it is
  `running_balance + amount`.
- **saga_step** - The wallet's own record of each registration and placement step it ran or compensated
  (in [V1__baseline.sql](betting-wallet/src/main/resources/db/migration/V1__baseline.sql)). Payouts need no
  row: the settlement id is the payout's transaction id, so a redelivered payout is approved from the
  ledger (a `bet-wager-payout` transaction under that id) before its accounts are looked up.

**Which record decides.** The wallet's `saga_step` holds the outcome of a step; its transactions hold
what was booked, keyed by the saga id, and never expire. A redelivery replies with the recorded outcome,
and a fresh claim whose transaction is already booked is approved from the ledger, neither looking at
funds. A compensation reverses only if the transaction exists. That is why approved, never-compensated
rows can expire (after 8 days, through a row-level TTL expression): the ledger says the same thing.
A rejected step has no corresponding forward transaction in the ledger. A compensated step may have
both the original transaction and its reversal, or neither. These step records are retained to
prevent a late request from executing the forward operation.

**Money.** `Money.isPositive()` returns true for zero, so callers that need a strictly positive amount
check the sign themselves. Amounts in zero-digit currencies such as JPY are rounded to whole units, but a
two-digit currency amount with the wrong scale is rejected, and a zero-digit amount loaded from a
`decimal(19,2)` column wouldn't compare equal to one created in code. Everything is in USD today.

**Step records are kept.** The customer service's `saga_step` has no TTL at all: it has no ledger to
fall back on. Its `spending_period` row holds only the sum spent per customer and period, not which bet
took how much, and it expires a day after its last change, so it can't tell whether a given placement
was approved, how much it took, or in which period. An expired step row would let a redelivered or late
request take spending credits again, or a compensation release credits it never took. The step records
that correctness depends on therefore grow without bound: every customer `saga_step` row, and every
rejected or compensated wallet row. At demo scale that's accepted; a production system would need to
archive them under a rule that keeps them for as long as a message can still arrive, not just expire
them.

# Customer Service

The service keeps customer registrations and the state of the registration journey.

[V1__baseline.sql](betting-customer/src/main/resources/db/migration/V1__baseline.sql)

- **customer**  - Customer registrations
- **saga** - State of each registration journey (see [Saga table](#saga-table))
- **saga_step** - The customer service's own record of each placement step it ran or compensated
- **spending_period** - What each customer has spent per period, against the budget

**Spending budgets.** A customer's spending budget applies per period: aligned buckets of
`app.spending.period` (one minute in the demo), computed in Java from the injected clock. The amount
spent per customer and period is a row in `spending_period`, so every instance sees the same budget
and a restart changes nothing. A placement step takes its stake with one conditional upsert, in the
same transaction as its `saga_step` claim and outbox reply:

    INSERT INTO spending_period (customer_id, period_start, spent, budget, currency) VALUES (...)
    ON CONFLICT (customer_id, period_start) DO UPDATE SET spent = spending_period.spent + excluded.spent
    WHERE spending_period.spent + excluded.spent <= spending_period.budget
    RETURNING period_start

A returned row means approved; the period goes into `saga_step`. A stake above the whole budget is
rejected before the upsert, and a check constraint (`spent >= 0 AND spent <= budget`) backs it up.
A compensation subtracts the stake from the period recorded in `saga_step`, in its own transaction, so
a release into an old period leaves the current one alone. A rolled-back attempt (a retried 40001)
takes nothing.

What follows from this design:

- **Fixed, aligned periods, not a rolling window.** A budget of 100.00 per minute allows 100.00 in
  10:42:00–10:43:00 and another 100.00 from 10:43:00, so up to twice the budget can be spent within one
  minute across a period boundary.
- **Credits are charged when the request is processed.** The period comes from the customer service's
  clock when it handles the placement request, not from when the bet was placed. A request delayed in
  Kafka is charged to the period it's processed in.
- **All instances need the same period setting.** Instances with different `app.spending.period` values
  compute different buckets, write different rows, and together can let a customer exceed the budget
  for any one period.
- **Clocks are assumed to be synchronised.** Each instance uses its own clock. A request near a boundary
  can be charged to the period before or after it, depending on which instance handles it.
- **Retention.** A period row expires a day after its last change, which bounds the period at one day
  (`MAX_PERIOD`): the service refuses to start with an `app.spending.period` shorter than 1 ms or longer
  than that TTL. A compensation whose period row has expired releases nothing.
- **Budgets don't change.** Registration sets every customer's budget to 100.00 USD. No API or other
  supported operation changes a budget or its currency afterwards (`Customer.setSpendingBudget` has no
  callers). The period row copies the budget when the first placement in that period creates it, and the
  upsert checks against that copy. Supporting budget changes would first need a decision about what a
  change does within the current period and in another currency; the demo doesn't define one.

# Wagering Service

The service keeps races and bets and the state of the placement and settlement journeys.

[V1__baseline.sql](betting-wagering/src/main/resources/db/migration/V1__baseline.sql)

- **race**  - A race at a given track, with a given horse and the fractional odds
- **bet**  - A customer bet for a given race
- **saga** - State of each placement and settlement journey (see [Saga table](#saga-table))

**Race lifecycle.** A race is open for betting until its settlement commits; there is no separate
closing step. Settlement is refused while a placement on the race is in flight
([Journeys](#journeys)), and placements are accepted meanwhile. Steady placement traffic on a race can
therefore keep settlement waiting until a moment when no placement is in flight.

**Odds type.** Odds are stored as `float` (FLOAT8, 64-bit) and held as a Java `double`. The payout
(`stake * odds + stake`) multiplies through `Double.toString`, so odds entered as decimal literals such as
2.1 are used exactly. Only odds that are computed, or that ever passed through a 32-bit `float`, can be
off by a cent. Revisit (`numeric` / `BigDecimal`) if odds are ever computed.

# Design Simplifications

Deliberate shortcuts that keep the demo small. Each one says what the system does, why, and what a
production design would do instead.

## Placement checks run in parallel

When a bet is placed, the wallet and the customer service get the request at the same time. The wallet
takes the stake from the customer's balance straight away, while the customer service checks the spending
limit. If the spending limit says no, the wallet has to give the stake back with a second transfer. For a
moment the customer sees a lower balance, and every bet rejected this way leaves two extra transactions in
the ledger (the wager and its reversal), four ledger rows in all.

This keeps the demo short: one request, two independent replies, one join, and a compensating transfer
you can watch happen.

A production design would avoid moving money for a bet that may still be refused. Either ask the customer
service first and the wallet only after it approves, or let the wallet put a hold on the stake (reserved,
not yet taken) and take it only once both services approve, releasing the hold otherwise. 

The same shortcut lets a wager be booked for a customer whose registration
is still pending, which can block that registration's rollback (see
[Registration rollback blocked by a wager](#registration-rollback-blocked-by-a-wager)).

## Registration can only be rejected by wagering

The registration saga has two participants. The wallet has no business rule that rejects a new
registration. The wagering service rejects a registration from a jurisdiction listed in
`app.registration.blocked-jurisdictions` (empty by default), framed as markets the operator isn't
licensed in. A rejection rolls the registration back: the customer ends in `ROLLBACK` and the wallet
compensates by reversing the welcome bonus, if it was booked
(see [Register in a blocked jurisdiction](DEMO.md#register-in-a-blocked-jurisdiction)).

A production design would check a rule like this in the customer service before starting the saga,
so an unsupported registration is refused up front, with no accounts created and nothing to
compensate. The saga would then only cover steps that can genuinely fail in another service.

# Appendix: Kafka Topics

The topics are created before any service starts (`scripts/create-topics.sh`, see README
[Start the Services](README.md#start-the-services)), with the partitions and cleanup policy of the services' `NewTopic`
beans. Left to the first changefeed write, a topic gets the broker defaults (1 partition, `delete`), the beans only
add partitions to it, and the changefeed resends its first batch after the change. Each service's changefeeds on
its outbox are created through Flyway. Only the stream joins' internal reply-pair topics are written by Kafka
Streams, not from an outbox. Dead-lettered records go to `<topic>.DLT` ([Listener failures](#listener-failures)).

| Topic                 | Purpose                                                                        |
|-----------------------|--------------------------------------------------------------------------------|
| registration          | Registration events published by betting-customer                              |
| placement             | Placement events published by betting-wagering                                 |
| settlement            | Settlement events published by betting-wagering                                |
| wallet-registration   | Registration reply events published by betting-wallet                          |
| wallet-placement      | Placement reply events published by betting-wallet                             |
| wallet-settlement     | Settlement reply events published by betting-wallet                            |
| wagering-registration | Registration reply events published by betting-wagering                        |
| customer-placement    | Placement reply events published by betting-customer                           |
| placement-replies     | Paired placement replies, internal to betting-wagering (stream join output)    |
| registration-replies  | Paired registration replies, internal to betting-customer (stream join output) |