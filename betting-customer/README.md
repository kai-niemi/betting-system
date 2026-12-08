# Customer Service

Port 8090, database `customer`. Orchestrates the **registration** journey and takes part in **bet
placement** through spending limits.

- Registration: `POST /api/customer/registration` creates the customer and starts the saga. The
  wallet's and wagering's replies are paired with a Kafka Streams join, and the decision goes out
  through the outbox. A reaper rolls back registrations that miss their deadline.
- Placement: checks the stake against the customer's spending budget for the current period and takes
  it, or gives it back on rollback (`saga_step`, `spending_period`).

See the root [README](../README.md#customer-service) for the journey tables and
[DESIGN.md](../DESIGN.md#customer-service) for the details.
