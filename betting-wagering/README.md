# Wagering Service

Port 8092, database `wagering`. Keeps races and bets, orchestrates **bet placement** and **bet
settlement**, and checks jurisdictions during **registration**.

- Placement: `POST /api/placement` records the bet and starts the saga. The wallet's and customer
  service's replies are paired with a Kafka Streams join, and the decision goes out through the outbox.
- Settlement: `POST /api/settlement/{raceId}` settles a race. Losing bets are settled at once, and each
  winning bet gets a payout request that the reaper re-sends until the wallet confirms it.
- Registration: approves a new customer unless the jurisdiction is blocked (`app.registration.blocked-jurisdictions`).

See the root [README](../README.md#wagering-service) and [DESIGN.md](../DESIGN.md#wagering-service).
