[![Java CI with Maven](https://github.com/kai-niemi/betting-system/actions/workflows/maven.yml/badge.svg?branch=main)](https://github.com/kai-niemi/betting-system/actions/workflows/maven.yml)

# Introduction

<!-- TOC -->

* [Introduction](#introduction)
* [Design Notes](#design-notes)
* [Building](#building)
    * [Prerequisites](#prerequisites)
    * [Setup](#setup)
        * [Clone the project](#clone-the-project)
        * [Build the executable jars](#build-the-executable-jars)
* [Demo Tutorial](#demo-tutorial)
    * [Docker Setup](#docker-setup)
    * [Manual Setup](#manual-setup)
        * [Create the databases](#create-the-databases)
        * [Setup and Start Kafka](#setup-and-start-kafka)
    * [Start the Services](#start-the-services)
    * [Custom Parameters (optional)](#custom-parameters-optional)
    * [Running the Demo](#running-the-demo)
        * [Customer Commands](#customer-commands)
        * [Wallet Commands](#wallet-commands)
        * [Wagering Commands](#wagering-commands)
        * [Admin Commands](#admin-commands)
* [System Description](#system-description)
    * [Journeys](#journeys)
        * [Registration](#registration)
        * [Bet placement](#bet-placement)
        * [Bet settlement](#bet-settlement)
        * [Timeouts](#timeouts)
    * [Business Invariants](#business-invariants)
        * [Customer](#customer)
        * [Wallet](#wallet)
        * [Wagering](#wagering)
        * [Saga outcomes](#saga-outcomes)
    * [Failure Handling](#failure-handling)
    * [Known Limitations](#known-limitations)
    * [Service Description](#service-description)
        * [Customer Service](#customer-service)
        * [Wallet Service](#wallet-service)
        * [Wagering Service](#wagering-service)
    * [API Testing](#api-testing)
* [Terms of Use](#terms-of-use)

<!-- TOC -->

<img  align="left" src="logo.png" alt="" width="128"/>

This is a betting system demo designed to demonstrate architectural patterns and mechanisms in the context of online
sports betting. In particular, it demonstrates how distributed business transactions can be implemented using sagas
instead of XA/2PC, without depending on a dedicated workflow orchestration engine.

The implementation uses local ACID transactions, transactional outboxes, change data capture (CDC), and at-least-once
message delivery to achieve exactly-once net business effects under the documented failure and recovery conditions.

The purpose is not to accurately model the domain complexity of sports betting, but to demonstrate how some of the
underlying mechanisms of such systems can be implemented.

The system consists of three microservices that together support the following customer journeys:

- **Customer Registration** - A player registers with a betting operator.
- **Bet Placement** - A player places a wager on a specific horse in a race.
- **Bet Settlement** - Open bets are settled with a win or loss outcome.

Each of these journeys represents a distributed business transaction implemented as a saga.
If you are unfamiliar with the Saga pattern, see
[this article](https://microservices.io/patterns/data/saga.html) for an introduction.

The system is built using Java, Spring Boot, CockroachDB and Kafka.
See [Prerequisites](#prerequisites) for version requirements.

# Design Notes

See [Design Notes](DESIGN.md) for details on all architectural patterns and mechanisms demonstrated.

# Building

The project builds executable JAR files for each deployable component or microservice.
These JAR files run on any platform for which there is a Java 21+ runtime.

## Prerequisites

| Component   | Expected minimum | Tested                                                                  | Download                                    |
|-------------|------------------|-------------------------------------------------------------------------|---------------------------------------------|
| JDK         | 21               | 21 (CI build and unit tests), 25.0.1 (full build and integration tests) | https://openjdk.org/projects/jdk/21         |
| Maven       | 3.6.3            | 3.9.5 (the bundled wrapper, `./mvnw`; installing Maven is optional)     | https://maven.apache.org                    |
| Spring Boot | 4.2              | 4.2.0 (the parent POM; comes with the build)                            | https://spring.io/projects/spring-boot      |
| CockroachDB | 26.1             | 26.4.0                                                                  | https://www.cockroachlabs.com/docs/releases |
| Kafka       | 3.6              | 4.1.0                                                                   | https://kafka.apache.org/downloads          |

The tested versions are the ones in `compose.yaml` and the Maven build. For Kafka, 4.1.0 is the broker;
the services use the 4.4.0 client libraries (Kafka clients and Kafka Streams) that come with Spring
Boot. The expected minimums are not tested.

## Setup

Install a JDK 21 or later (see [Prerequisites](#prerequisites)) and check it with `java --version`.

### Clone the project

    git clone https://github.com/kai-niemi/betting-system.git betting-system

### Build the executable jars

    cd betting-system
    chmod +x mvnw
    ./mvnw clean install

The executable jars are now found under each respective module's `target` directory.

# Demo Tutorial

## Docker Setup

To run the demo locally, you need to have Docker installed on your machine.
You can download and install Docker from the official website: https://www.docker.com/products/docker-desktop.

Once Docker is installed, run the following command:

    scripts/docker-up.sh

This starts the infrastructure only, CockroachDB (`localhost:26257`) and Kafka (`localhost:9092`),
and creates the databases. The services run on the host; see [Start the Services](#start-the-services).

The single-node CockroachDB cluster needs no license key for local development. A multi-node or
production deployment does, for example an Enterprise Free license; see the
[licensing FAQ](https://www.cockroachlabs.com/docs/stable/licensing-faqs).

## Manual Setup

Skip this section if you are using Docker.

### Create the databases

For deploying a local CockroachDB cluster, see
https://www.cockroachlabs.com/docs/stable/start-a-local-cluster.

Create the databases and enable range feeds:

```shell
cockroach sql --insecure --host=localhost --file scripts/cockroach/init.sql
```

### Setup and Start Kafka

Kafka carries the saga messages between the services, and Kafka Streams pairs each journey's
replies. You can either use a managed Kafka cluster or a local self-hosted setup. In
the latter case, just follow the [quickstart](https://kafka.apache.org/quickstart) guidelines to
setup a vanilla Kafka instance.

Depending on your network setup, you may need to edit the following in `config/server.properties`:

    listeners=PLAINTEXT://..
    advertised.listeners=PLAINTEXT://

Then start Kafka in daemon mode:

    bin/kafka-server-start.sh -daemon config/server.properties

## Start the Services

Each service has REST (hypermedia driven) API endpoints and no shell of its own. The journeys are
started either through the APIs or through the separate shell client (`scripts/run-client.sh`, see
[Running the Demo](#running-the-demo)), which drives those APIs.

Start the services in three separate shell sessions (order does not matter):

```shell
scripts/run-customer.sh
scripts/run-wallet.sh
scripts/run-wagering.sh
```

Or start all three in the background with `scripts/run-all.sh` (logs in `.log/`).

Now you should have all three services up and running locally and listening on the following ports:

| Service  | Required | API / Front-end       | Capability                                                                                  |
|----------|:---------|-----------------------|---------------------------------------------------------------------------------------------|
| customer | Yes      | http://localhost:8090 | Orchestrates the registration journey                                                       |
| wallet   | Yes      | http://localhost:8091 | Manages monetary accounts for customers and operators using a double-entry financial ledger |
| wagering | Yes      | http://localhost:8092 | Orchestrates the bet placement and settlement journeys                                      |

You can verify with curl:

```shell
curl http://localhost:8090 -i -X GET
curl http://localhost:8091 -i -X GET
curl http://localhost:8092 -i -X GET
```

To check the whole system end to end, run the smoke test against the running services. It
registers two customers (one in Malta, which the docker profile blocks, so that registration is
rolled back), places and settles a bet, then checks the ledger invariants in SQL. It exits
non-zero with a message on the first failure:

```shell
scripts/smoke-test.sh
```

Other scripts in `scripts/` for running the demo by hand:

| Script                      | What it does                                                                                                            |
|-----------------------------|-------------------------------------------------------------------------------------------------------------------------|
| `open-endpoints.sh`         | Opens the three service APIs in the browser                                                                             |
| `tail-kafka.sh [topic]`     | Follows a Kafka topic (asks which one if none is given)                                                                 |
| `demo-lost-confirmation.sh` | Controlled payout-recovery demo; moves Kafka offsets, restarts wagering ([details](DEMO.md#lose-a-payout-confirmation)) |
| `create-topics.sh`          | Creates the Kafka topics with their partitions and cleanup policy (run by `docker-up.sh` and the reset scripts)         |
| `reset-all.sh`              | Destroys all database and Kafka data and the local stream state, for a fresh start (services stopped)                   |
| `reset-kafka.sh`            | Deletes all Kafka data (services stopped)                                                                               |
| `reset-streams.sh`          | Deletes the local Kafka Streams state in `.tmp/kafka-streams` (services stopped)                                        |
| `cockroach/drop.sql`        | Drops the demo databases (`cockroach sql --file`); `cockroach/init.sql` creates them                                    |

## Custom Parameters (optional)

See [Common Application Properties](https://docs.spring.io/spring-boot/appendix/application-properties/index.html)
on how to tailor the application context.
All parameters can be overridden through the CLI.

For example:

    java -jar betting-wallet/target/betting-wallet.jar \
    --spring.datasource.url="jdbc:postgresql://my_fancy_cluster.aws-eu-north-1.cockroachlabs.cloud:26257/wallet?sslmode=verify-full&sslrootcert=$HOME/Library/CockroachCloud/certs/<uuid>/cluster-name-ca.crt" \
    --spring.datasource.username=craig \
    --spring.datasource.password=*** \
    --spring.kafka.bootstrap-servers=<kafka-local-ip>:9092 \
    --spring.flyway.placeholders.cdc-sink-url=kafka://<kafka-public-ip>:9092

The services have no interactive shell, so any of them can run in the background as is. The first
argument of a `run-*.sh` script is the Spring profile (default `docker`):

    nohup scripts/run-wallet.sh > wallet.log 2>&1 &

## Running the Demo

Start the shell client used to kick off the different customer journeys or sagas:

```shell
scripts/run-client.sh
```

Type `help` for command guidance (or TAB for command completion).

### Customer Commands

The customer service orchestrates the **registration** journey.

To register a customer, type:

    register

It registers in the form's jurisdiction (SE). To choose another, add `--jurisdiction` (alias `-j`), for
example `register --jurisdiction FI`; TAB completes the codes, with the country for each.

To list all customers, type:

    list registrations

### Wallet Commands

The wallet service does not orchestrate any journeys, only participates in them. It provides a
financial ledger using double-entry principles and an account plan for customer and operator
accounts. The accounts are created when a customer is registered.

To list customer accounts, type:

    list customer accounts

To list operator accounts, type:

    list operator accounts

### Wagering Commands

The wagering service orchestrates the **bet placement** and **bet settlement** journeys.

To place a bet on a random race, type the following. It bets for the customer registered last in
the session, or else a random approved customer; with no approved customer it refuses (register one
first, or give `--customerId`):

    place bet

To choose the stake (in the form's currency, USD by default), add `--stake` (alias `-s`), for example
`place bet --stake 12.50`. To bet on a given race (ids from `list races`), add `--raceId`.

To settle the race of the last bet placed in the session, type:

    settle race

A race is settled as a whole: every approved bet on it is settled with the same outcome. Add
`--raceId` to settle another race, and `--outcome win` or `--outcome lose` (random if omitted). The
client follows the race's settlement form, which an open race advertises and a settled one doesn't.

To settle every race that has unsettled bets, with one outcome for all of them (`--outcome`, random
if omitted), type:

    settle races

Races with a placement still waiting for its replies are skipped; settle them again later.

To list the approved bets of the customer you registered last (the first 15, or `--limit` of
them), type the command below. Add `--customerId` for another customer. With neither, it lists
every customer's bets:

    list customer bets

To list every customer's approved bets, type:

    list all bets

To list races with their ids (the first 15, or `--limit` of them), type:

    list races

### Admin Commands

To step the client's own log level (the `se.cloudneutral.betting` loggers in the shell, not the
services) through TRACE, DEBUG, INFO, WARN and ERROR, one level per call, type:

    log-levels

---

# System Description

This section contains additional information about the system rules and service roles.

## Journeys

These are the main journeys that the system supports. Each journey is orchestrated by
a service and involves multiple services.

### Registration

The customer service creates the customer and asks the wallet and the wagering service in parallel. The
wallet opens the accounts and grants a welcome bonus; wagering rejects a blocked jurisdiction
(`app.registration.blocked-jurisdictions`). A stream join pairs the replies and the customer service
decides whether to approve the registration or roll it back. On rollback, the wallet compensates
by reversing the welcome bonus, if booked.

### Bet placement

The wagering service creates the bet and asks the wallet (takes the stake) and the customer service
(takes spending budget) in parallel. A stream join pairs the replies and wagering decides. If one
approves and the other rejects, the placement is rolled back and the approving side undoes its step.

### Bet settlement

Settling a race settles every approved bet on it; a race with a placement still in flight is refused
(`409 Conflict`). A losing bet is settled at once. For a winning bet the wallet pays once (the request id
is the payout's transaction id), and the bet is marked settled when the wallet confirms. A payout is
never rolled back: an unconfirmed request is re-sent until confirmed. Only a payout the wallet rejects
is abandoned.

### Timeouts

Each orchestrator keeps a saga row per journey with a deadline. A placement or registration still
awaiting replies after 7 minutes is rolled back, triggering compensation at each participant.
An unconfirmed payout is sent again every 2 minutes until the wallet confirms it; a payout
the wallet rejects is abandoned, with a log line, and not sent again.

## Business Invariants

These are the intended business rule invariants: they define correct execution and outcomes, during
normal operation as well as during infrastructure disruptions, workload contention and traffic bursts.
[Known Limitations](#known-limitations) lists the conditions under which the current demo can violate
them.

### Customer

- Customers must first register in the system.
- Customers must have a spending budget.
- The remaining spending budget must never be negative.
- An approved bet placement requires an approved registration and sufficient spending credits.
- The spending budget applies per one-minute period, in aligned buckets (10:42:00 to 10:43:00, and so on), a
  short period chosen for demo purposes.

### Wallet

- Operators have *expense* accounts that can carry both positive and negative balances.
- Customers have *liability* accounts whose balances must remain non-negative.
- Funds are transferred exclusively between operator and customer accounts and recorded in a double-entry ledger.
- The sum of all account balances must always equal zero as a fundamental ledger integrity constraint.

### Wagering

- Bets can only be placed on unsettled races.
- A bet can have a win or loss outcome.
- A win outcome pays the stake times the odds, plus the stake back (fractional odds: a 10.00 stake at odds 2.1 pays
  31.00).
- A loss outcome pays out nothing.
- Winning bets are marked settled only after the wallet confirms the payout; losing bets need no payout.

### Saga outcomes

- A rolled-back registration leaves no welcome bonus, once the wallet has completed the rollback (see
  [Known Limitations](#known-limitations) for a rollback that can't complete on its own).
- A rolled-back placement leaves no stake debited and no spending credits taken, once the participants have
  processed the rollback. The coordinator's `ROLLBACK` is the decision; it doesn't track the compensations (see
  [Known Limitations](#known-limitations)).
- Every approved bet is eventually settled once its race is settled, unless the wallet rejects its payout (see 
  [Known Limitations](#known-limitations)).
- A winning bet is paid at most once.

## Failure Handling

The typical failure modes, and how the system handles them. [Listener failures](DESIGN.md#listener-failures)
and [Recovery horizons](DESIGN.md#recovery-horizons) have the detail.

- **Transaction conflicts under contention.** Every transaction runs at SERIALIZABLE; a conflict fails with
  `40001` and `@TransactionBoundary` retries it (5 retries, from 50 ms with jitter). Locks reduce retries
  but don't rule them out (see [Why SERIALIZABLE](DESIGN.md#why-serializable)).
- **Redelivered messages.** Participants record each step in `saga_step`, wallet transfers use ids derived
  from the saga, and coordinators change their `saga` row with a compare-and-set, so a duplicate gets the
  recorded outcome. Repeated HTTP requests are covered by the `Idempotency-Key` header for 24 hours by
  default; saga-level duplicate suppression has no such horizon. A request can arrive after its own
  rollback (they have different record keys, so Kafka doesn't order them); the rollback is recorded and the late
  request ignored.
- **A crash between commit and publish.** Events go to the outbox in the same transaction and a
  changefeed publishes them, resuming from its checkpoint after a crash within the garbage-collection
  window. A rolled-back transaction publishes nothing.
- **A commit with an unknown outcome** (`40003`). Not retried by `@TransactionBoundary`; the listener
  re-runs the idempotent step. Argued from the code, not demonstrated.
- **A participant that is down or slow.** Its requests wait in Kafka. After 7 minutes the reaper rolls the
  placement or registration back; an unconfirmed payout is re-sent every 2 minutes.
- **Unknown customers or accounts.** The wallet answers `rejected` instead of failing, so the journey ends.
- **Poison messages.** A record a listener can't process is retried twice, then published to `<topic>.DLT`.
  An undecided registration or placement is rolled back by the reaper, and an unconfirmed payout is re-sent; 
  a dead-lettered compensation is not recovered.

## Known Limitations

- A winning bet whose payout the wallet rejects (no such customer or operator account) is abandoned and
  stays unsettled: automatic retries stop, though a later approval still settles it. The demo has no
  operation to resume it; that takes operational intervention. The supported operations can't make an
  account go missing, so this takes changes made directly in the database (see
  [Abandoned payouts](DESIGN.md#abandoned-payouts)).
- The coordinator doesn't track compensations. A `ROLLBACK` saga means the rollback was decided, not that
  the bonus, the wager or the spending credits have been given back. A compensation that fails until it
  is dead-lettered is not retried by the reaper and needs operational intervention.
- A race stays open for betting until its settlement commits, and settlement is refused while a placement
  on it is in flight, so steady placement traffic can delay settlement. A race and all its payout
  obligations are settled in one database transaction; its size limits haven't been measured.
- Spending budgets are fixed, aligned periods charged when the customer service processes the request, and
  every budget is 100.00 USD for good; see [Customer Service](DESIGN.md#customer-service) for the
  assumptions (same period setting on every instance, synchronised clocks).
- Participant step records that correctness depends on are kept forever, so they grow without bound, and
  durable step records don't make lost messages recoverable (see
  [Recovery horizons](DESIGN.md#recovery-horizons)).
- The wallet and the customer service check a placement in parallel, so a bet rejected by the customer
  service can temporarily reduce the customer's balance, leaving two transactions in the ledger:
  the wager and its reversal.
- A registration rollback can fail while a wager for the still-pending customer is booked against the
  welcome bonus: the wallet doesn't check the registration, and the two rollbacks aren't ordered.
  If the listener exhausts its retries, the rollback is dead-lettered and not recovered automatically.
  The customer remains `rollback` with the bonus until compensation succeeds through explicit redelivery
  (see [Registration rollback blocked by a wager](DESIGN.md#registration-rollback-blocked-by-a-wager)).
- A placement or registration whose two replies don't fit the expected approve/reject combinations is
  not decided and waits for the reaper to roll it back; the participants never send such replies today.
- A consumer group without committed offsets reads its topics from the start, so if a group id changes
  while the topics still hold data, the service replays them back to the topic retention; replays are
  deduplicated.

## Service Description

A more detailed description of each service's role and responsibilities in the system.

### Customer Service

The customer service coordinates the **registration** journey, started from its API, and participates in **placement**.

| Journey      | Forward Action                                                  | Rollback Action                                                |
|--------------|-----------------------------------------------------------------|----------------------------------------------------------------|
| registration | Coordinator: creates the customer (`PENDING`) and decides       | Coordinator: marks the customer `ROLLBACK`; the record is kept |
| placement    | Takes spending credits if enough of the period's budget remains | Gives the credits back to the period they were taken from      |
| settlement   | Not a participant                                               | Not a participant                                              |

### Wallet Service

The wallet service does not orchestrate any journeys, only participates in them. It provides a
financial double-entry ledger with an account plan for customer and operator accounts.

| Journey      | Forward Action                                                                              | Rollback Action                                                   |
|--------------|---------------------------------------------------------------------------------------------|-------------------------------------------------------------------|
| registration | Creates the customer account, and the operator account if needed. Grants the welcome bonus. | Keeps the accounts. Reverses the welcome bonus, if it was booked. |
| placement    | Debits the customer account with the stake.                                                 | Reverses the wager, if it was booked.                             |
| settlement   | Credits the customer account with the payout, once per bet.                                 | None (an unconfirmed payout is re-sent, never rolled back)        |

### Wagering Service

The wagering service coordinates the **placement** and **settlement** journeys, started from its API, and participates 
in **registration**.

| Journey      | Forward Action                                                                                            | Rollback Action                            |
|--------------|-----------------------------------------------------------------------------------------------------------|--------------------------------------------|
| registration | Approves the registration unless the jurisdiction is blocked                                              | Nothing                                    |
| placement    | Coordinator: creates the bet (`PENDING`) and decides                                                      | Coordinator: marks the bet `ROLLBACK`      |
| settlement   | Coordinator: settles losing bets at once; marks a winning bet settled once the wallet confirms the payout | None (payouts are re-sent until confirmed) |

## API Testing

The services also provide REST APIs for initiating the bet placement, bet settlement
and registration journeys. See [demo](DEMO.md) for a tutorial.

# Terms of Use

See [MIT](LICENSE.txt) for terms and conditions.
