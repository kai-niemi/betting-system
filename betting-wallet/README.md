# Wallet Service

Port 8091, database `wallet`. A double-entry ledger of customer and operator accounts. It doesn't
orchestrate anything; it takes part in all three journeys.

- Registration: opens the customer account (and an operator account on demand) and books the welcome
  bonus.
- Placement: books the wager, or reverses it on rollback.
- Settlement: pays out a winning bet once, using the settlement id as the transaction id.

The registration and wager steps are recorded in `saga_step` in the same transaction as their effect
and reply, so a redelivered request is answered with the recorded outcome. See the root
[README](../README.md#wallet-service) and [DESIGN.md](../DESIGN.md#wallet-service).
