# API Demo

This guide runs the journeys through the REST APIs with cURL and jq, against the services started with
the `docker` profile (`scripts/run-all.sh`). Registration and placement POST requests require an
`Idempotency-Key` header. Repeating the same request with the same key within the retention period
replays the original response.

Each form is a HAL-FORMS document: the request fields plus `_links` and `_templates`. The commands below
strip the hypermedia parts with jq before posting the fields back.

Run the blocks in order, in one shell: each `Location` header is kept in a variable (`CUSTOMER`,
`BET_LOCATION`, `RACE` and so on) that later blocks use. You need cURL 7.84 or later (for
`%header{location}`), jq and `uuidgen` (on Debian and Ubuntu, `apt install uuid-runtime`). Statuses are
returned in lower case: `pending`, `approved`, `rejected`, `rollback`.

The polling loops have no timeout; interrupt them if a journey doesn't complete.

## Register a customer (customer service)

Get a registration form (random name and email) and post it back. The service answers `201 Created`
with the new customer in the `Location` header:

    curl -s http://localhost:8090/api/customer/registration | jq 'del(._links, ._templates)' > registration.json
    CUSTOMER_LOCATION=$(curl -s -o /dev/null -w '%header{location}' -X POST http://localhost:8090/api/customer/registration \
        -H "Content-Type: application/json" -H "Idempotency-Key: $(uuidgen)" -d @registration.json)
    CUSTOMER=${CUSTOMER_LOCATION##*/}
    echo "$CUSTOMER_LOCATION"

The customer starts `pending` and is `approved` a few seconds later, once the wallet has opened the
accounts (with a 250.00 welcome bonus) and the wagering service has approved the jurisdiction:

    until [ "$(curl -s "$CUSTOMER_LOCATION" | jq -r .status)" != pending ]; do sleep 1; done
    curl -s "$CUSTOMER_LOCATION" | jq .status

The wallet keeps the account under the customer's id (`foreignId`). Its balance is the welcome bonus:

    curl -s 'http://localhost:8091/api/account/customer?size=1000' \
        | jq --arg c "$CUSTOMER" '.. | objects | select(.foreignId? == $c) | .balance'

## Replay a registration

Post the same form twice under one `Idempotency-Key`. Both answers are `201 Created` with the same
`Location`; the second carries `Idempotency-Replayed: true` and registers nobody:

    curl -s http://localhost:8090/api/customer/registration | jq 'del(._links, ._templates)' > replay.json
    KEY=$(uuidgen)
    for i in 1 2; do
        curl -s -o /dev/null -w '%{http_code} %header{location} replayed=%header{idempotency-replayed}\n' \
            -X POST http://localhost:8090/api/customer/registration \
            -H "Content-Type: application/json" -H "Idempotency-Key: $KEY" -d @replay.json
    done

## Register in a blocked jurisdiction

With the `docker` profile the wagering service rejects registrations from Malta
(`app.registration.blocked-jurisdictions: MT`), so this registration is rolled back. Take a fresh form
(the email must be unique) and change the jurisdiction:

    curl -s http://localhost:8090/api/customer/registration \
        | jq 'del(._links, ._templates) | .jurisdiction = "mt"' > blocked.json
    BLOCKED_LOCATION=$(curl -s -o /dev/null -w '%header{location}' -X POST http://localhost:8090/api/customer/registration \
        -H "Content-Type: application/json" -H "Idempotency-Key: $(uuidgen)" -d @blocked.json)
    BLOCKED=${BLOCKED_LOCATION##*/}

The customer ends in `rollback`:

    until [ "$(curl -s "$BLOCKED_LOCATION" | jq -r .status)" != pending ]; do sleep 1; done
    curl -s "$BLOCKED_LOCATION" | jq .status

The wallet reverses the welcome bonus when the rollback decision reaches it, which can be a moment after
the status changes. Wait for the balance to reach 0.00:

    until curl -s 'http://localhost:8091/api/account/customer?size=1000' \
        | jq -e --arg c "$BLOCKED" '.. | objects | select(.foreignId? == $c) | .balance
              | (if type == "object" then .amount else . end) | tonumber == 0' > /dev/null; do sleep 1; done
    curl -s 'http://localhost:8091/api/account/customer?size=1000' \
        | jq --arg c "$BLOCKED" '.. | objects | select(.foreignId? == $c) | .balance'

## Place a bet (wagering service)

Get a placement form (a random open race and a 5.00 stake), put in the approved customer's id and post
it. The service answers `201 Created` with the bet in the `Location` header:

    curl -s http://localhost:8092/api/placement \
        | jq --arg customer "$CUSTOMER" 'del(._links, ._templates) | .customerId = $customer' > placement.json
    RACE=$(jq -r .raceId placement.json)
    BET_LOCATION=$(curl -s -o /dev/null -w '%header{location}' -X POST http://localhost:8092/api/placement \
        -H "Content-Type: application/json" -H "Idempotency-Key: $(uuidgen)" -d @placement.json)
    echo "$BET_LOCATION"

The bet's placement status goes from `pending` to `approved` once both the wallet (stake taken) and the
customer service (spending limit) have approved:

    until [ "$(curl -s "$BET_LOCATION" | jq -r .placementStatus)" != pending ]; do sleep 1; done
    curl -s "$BET_LOCATION" | jq .placementStatus

## Settle a race (wagering service)

Settle the bet's race as a win. Expect `200 OK`:

    curl -si -X POST http://localhost:8092/api/settlement/$RACE \
        -H "Content-Type: application/json" -d '{"outcome": "win"}'

The winning bet is marked settled once the wallet has booked the payout (stake × odds plus the stake
back). The customer's balance is then the 250.00 bonus, less the 5.00 stake, plus the payout:

    until [ "$(curl -s "$BET_LOCATION" | jq -r .settled)" = true ]; do sleep 1; done
    curl -s "$BET_LOCATION" | jq '{settled, settlementStatus, payout}'
    curl -s 'http://localhost:8091/api/account/customer?size=1000' \
        | jq --arg c "$CUSTOMER" '.. | objects | select(.foreignId? == $c) | .balance'

Settling the same race again is refused with `409 Conflict`: a race is settled once, and no payout is
made twice.

    curl -si -X POST http://localhost:8092/api/settlement/$RACE \
        -H "Content-Type: application/json" -d '{"outcome": "win"}'

To settle every race that has unsettled bets in one go, post the settlement form back to
`/api/settlement` (races already settled, and races with a placement still waiting for its replies,
are skipped; settling such a race by id is refused with `409 Conflict` until the placement is decided):

    curl -s http://localhost:8092/api/settlement | jq 'del(._links, ._templates)' > settlement.json
    curl -si -X POST http://localhost:8092/api/settlement -H "Content-Type: application/json" -d @settlement.json

## Lose a payout confirmation

This demonstration shows how a payout is recovered when its confirmation isn't processed by the wagering service.

The script deliberately skips the original confirmation by resetting a Kafka consumer-group offset. After the settlement
deadline, the reaper re-sends the payout request with the same settlement id. The wallet confirms the existing payout
without paying again; its log shows `Bet payout already booked, confirmed again without booking`.

The script verifies that the bet is settled through a re-sent request, with one payout transaction and one credit to the
customer's balance.

Run this only in an isolated demo environment: it changes Kafka consumer-group offsets and stops and restarts the
wagering service. A run takes about three minutes and can fail to demonstrate recovery if the original confirmation is
processed before wagering stops. The script then exits with status 2.

    scripts/demo-lost-confirmation.sh

See [Recovery horizons](DESIGN.md#recovery-horizons) for the underlying recovery mechanism.

## Smoke test

`scripts/smoke-test.sh` runs the journeys above against the running services (registration, a blocked
registration, a bet, its settlement; not the lost confirmation) and then checks the README invariants in SQL. It exits non-zero
with a message on the first failure:

    scripts/smoke-test.sh
