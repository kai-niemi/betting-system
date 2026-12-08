# Betting API

The contract shared by all services and the client: plain classes with Jackson, HATEOAS and JPA
annotations, no Spring beans.

- `event`: the outbox event envelopes (`OutboxEvent` and one per journey), `TopicNames`, and `SagaIds`
  for the derived event ids of decisions and payout requests.
- `http`: the journey payloads (`RegistrationJourney`, `BetPlacementJourney`, `BetSettlementJourney`)
  that travel both over HTTP and as saga messages, plus shared web constants and problem types.
- `model`: `Money` (note that `isPositive()` means `>= 0`), `Status`, `Jurisdiction`, `BetType` and
  `Outcome`.

See [DESIGN.md](../DESIGN.md#saga-coordination) for how the events are used.
