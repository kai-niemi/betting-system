#!/usr/bin/env bash
#
# Controlled demonstration of missing-confirmation recovery for a payout, against the running demo
# (docker profile, default databases and topics). Start the infrastructure and the three services
# first (scripts/run-all.sh).
#
#   1. register a customer and place a bet on an open race that has no other bets
#   2. settle the race as a win, and stop the wagering service at once
#   3. the wallet pays and confirms while wagering is down
#   4. move wagering's consumer group on wallet-settlement past that confirmation, so it is never processed
#   5. start wagering again; the settlement stays AWAITING_PAYOUT
#   6. after the settlement deadline the reaper re-sends the payout request with the same settlement id
#   7. the wallet finds the payout already booked and confirms again; wagering marks the bet PAID
#
# What it changes: it resets no database contents, but it CHANGES KAFKA CONSUMER-GROUP OFFSETS (wagering's
# group on wallet-settlement) and it stops and restarts the wagering service. Run it in an isolated demo
# environment: it refuses to start while a placement is in flight or a settlement awaits its payout, and
# it refuses to move the offsets if that would skip any record other than this settlement's
# confirmation.
#
# The wagering process it starts is not managed by the run-all.sh invocation that started the other
# services (Ctrl+C there won't stop it); the script prints the command to stop it. If the script fails
# while wagering is stopped, it starts wagering again, or prints how to.
#
# Exit status: 0 recovery demonstrated; 1 failure (environment, precondition or assertion);
# 2 unsuccessful attempt: the original confirmation was processed before wagering stopped, so the
# attempt doesn't show recovery by re-sending. Run it again.
#
# Takes about three minutes (settlement deadline 2 minutes, reaper every 30 seconds).
# Needs curl, jq, lsof, pgrep and docker compose.

set -euo pipefail

cd "$(dirname "$0")/.."

CUSTOMER_URL=${CUSTOMER_URL:-http://localhost:8090}
WAGERING_URL=${WAGERING_URL:-http://localhost:8092}
WALLET_URL=${WALLET_URL:-http://localhost:8091}
WAGERING_PORT=${WAGERING_PORT:-8092}
WAGERING_JAR=betting-wagering/target/betting-wagering.jar
PROFILES=${PROFILES:-docker}
GROUP=betting-decision # wagering's consumer group for wallet-settlement
REQUEST_TOPIC=settlement
REPLY_TOPIC=wallet-settlement
TIMEOUT=${DEMO_TIMEOUT:-300}

wagering_stopped=0
new_pid=""

generate_uuid() {
    if command -v uuidgen >/dev/null 2>&1; then
        uuidgen | tr '[:upper:]' '[:lower:]'
    elif command -v powershell.exe >/dev/null 2>&1; then
        powershell.exe -NoProfile -Command '[guid]::NewGuid().ToString()' | tr -d '\r'
    elif [[ -r /proc/sys/kernel/random/uuid ]]; then
        cat /proc/sys/kernel/random/uuid
    else
        echo "No UUID generator available" >&2
        return 1
    fi
}

fail() {
    echo "DEMO FAILED: $*" >&2
    exit 1
}

unsuccessful() {
    echo "DEMO UNSUCCESSFUL: $*" >&2
    exit 2
}

step() {
    echo
    echo "--- $(date -u +%H:%M:%S) $*"
}

for tool in curl jq lsof pgrep docker; do
    command -v "$tool" > /dev/null || fail "$tool is not installed"
done

sql() {
    docker compose exec -T cockroachdb cockroach sql --insecure --format=tsv -e "$1" 2> /dev/null \
        | sed -n '2p' | tr -d '\r'
}

await_sql() {
    local description=$1 query=$2 expected=$3 actual=""
    for ((i = 0; i < TIMEOUT; i++)); do
        actual=$(sql "$query")
        [[ "$actual" == "$expected" ]] && return 0
        sleep 1
    done
    fail "$description: expected '$expected', got '$actual' after ${TIMEOUT}s"
}

expect_sql() {
    local description=$1 query=$2 expected=$3 actual
    actual=$(sql "$query")
    [[ "$actual" == "$expected" ]] || fail "$description: expected '$expected', got '$actual'"
    echo "    ok: $description = $actual"
}

expect() {
    local description=$1 actual=$2 expected=$3
    [[ "$actual" == "$expected" ]] || fail "$description: expected '$expected', got '$actual'"
    echo "    ok: $description = $actual"
}

post_created() {
    local url=$1 body=$2 headers location
    headers=$(curl -s -o /dev/null -D - -X POST "$url" \
        -H "Content-Type: application/json" \
        -H "Idempotency-Key: $(generate_uuid)" \
        -d "$body") || fail "POST $url: no response"
    grep -q "^HTTP/[0-9.]* 201" <<< "$headers" || fail "POST $url: expected 201, got: $(head -1 <<< "$headers")"
    location=$(grep -i '^location:' <<< "$headers" | tr -d '\r' | awk '{print $2}')
    echo "${location##*/}"
}

kafka() {
    docker compose exec -T kafka "/opt/kafka/bin/$1" --bootstrap-server kafka:29092 "${@:2}"
}

# Every record on a topic as "partition<TAB>offset<TAB>eventId<TAB>entityId<TAB>status<TAB>statusDetail",
# read from the changefeed envelope's payload (records that aren't JSON are listed with empty fields)
records() {
    kafka kafka-console-consumer.sh --topic "$1" --from-beginning --timeout-ms 8000 \
        --property print.partition=true --property print.offset=true 2> /dev/null \
        | jq -R -r 'split("\t") as $f
            | select(($f | length) >= 3 and ($f[0] | startswith("Partition:")))
            | (($f[2:] | join("\t")) | fromjson? // {}) as $v
            | [($f[0] | ltrimstr("Partition:")), ($f[1] | ltrimstr("Offset:")),
               ($v.payload.eventId // ""), ($v.payload.entityId // ""),
               ($v.payload.status // ""), ($v.payload.statusDetail // "")] | @tsv' || true
}

# The records of one topic that belong to the settlement under test
records_of_settlement() {
    records "$1" | awk -F'\t' -v id="$settlement" '$3 == id'
}

# Committed offsets of the group on the reply topic, as "partition current-offset log-end-offset"
group_offsets() {
    kafka kafka-consumer-groups.sh --describe --group "$GROUP" 2> /dev/null \
        | awk -v topic="$REPLY_TOPIC" '$2 == topic { print $3, $4, $5 }' | sort -n
}

group_state() {
    kafka kafka-consumer-groups.sh --describe --group "$GROUP" --state 2> /dev/null \
        | awk -v group="$GROUP" '$1 == group { print $(NF-1) }' || true
}

await_group_state() {
    local expected=$1 state=""
    for ((i = 0; i < 120; i++)); do
        state=$(group_state)
        [[ "$state" == "$expected" ]] && return 0
        sleep 1
    done
    fail "consumer group $GROUP did not become $expected (state '$state')"
}

wagering_pid() {
    lsof -nP -iTCP:"$WAGERING_PORT" -sTCP:LISTEN -t 2> /dev/null | head -1 || true
}

wagering_processes() {
    pgrep -f "$WAGERING_JAR" 2> /dev/null | wc -l | tr -d ' '
}

# Starts one wagering process and waits for it to answer; returns non-zero instead of failing, so the
# exit trap can use it too
start_wagering() {
    if [[ "$(wagering_processes)" != "0" ]]; then
        echo "    a wagering process is already running; not starting another" >&2
        return 1
    fi
    nohup java -jar "$WAGERING_JAR" --spring.profiles.active="$PROFILES" >> .log/betting-wagering.log 2>&1 &
    new_pid=$!
    for ((i = 0; i < 120; i++)); do
        curl -sf -o /dev/null "$WAGERING_URL/" && return 0
        kill -0 "$new_pid" 2> /dev/null || return 1
        sleep 1
    done
    return 1
}

# If the script fails while wagering is stopped, start it again (it resumes from the group's committed
# offsets), or say how to; the original exit status is kept
on_exit() {
    local status=$?
    if ((status != 0 && wagering_stopped)) && [[ -z "$(wagering_pid)" ]]; then
        echo >&2
        echo "--- Restoring the wagering service after the failure (exit status $status kept)" >&2
        if start_wagering; then
            echo "    wagering started again: PID $new_pid (not managed by run-all.sh; stop it with: kill $new_pid)" >&2
        else
            echo "    COULD NOT RESTART WAGERING. Start it with:" >&2
            echo "      java -jar $WAGERING_JAR --spring.profiles.active=$PROFILES" >&2
            echo "    or restart all services with scripts/run-all.sh" >&2
        fi
    fi
    exit "$status"
}
trap on_exit EXIT

step "Preconditions: services up, one wagering process, an isolated environment"
for url in "$CUSTOMER_URL" "$WALLET_URL" "$WAGERING_URL"; do
    curl -sf -o /dev/null "$url/" || fail "$url is not answering; start the services (scripts/run-all.sh)"
done
[[ -f "$WAGERING_JAR" ]] || fail "$WAGERING_JAR not built"
pid=$(wagering_pid)
[[ -n "$pid" ]] || fail "no process listening on port $WAGERING_PORT"
[[ "$(wagering_processes)" == "1" ]] || fail "expected one wagering process, found $(wagering_processes)"
echo "    wagering service: PID $pid"
expect_sql "placements in flight" \
    "SELECT count(*) FROM wagering.saga WHERE type = 'placement' AND state = 'AWAITING_REPLIES'" "0"
expect_sql "settlements awaiting a payout" \
    "SELECT count(*) FROM wagering.saga WHERE type = 'settlement' AND state = 'AWAITING_PAYOUT'" "0"
race=$(sql "SELECT r.id FROM wagering.race r WHERE r.outcome = 'PENDING'
            AND NOT EXISTS (SELECT 1 FROM wagering.bet b WHERE b.race_id = r.id) ORDER BY r.inserted_at LIMIT 1")
[[ -n "$race" ]] || fail "no open race without bets in the wagering database"
echo "    open race without bets: $race"

step "Register a customer and place a 5.00 bet on that race"
customer=$(post_created "$CUSTOMER_URL/api/customer/registration" "$(jq -n \
    --arg operatorId "$(generate_uuid | tr '[:upper:]' '[:lower:]')" \
    --arg email "lost.$(generate_uuid | cut -c1-8 | tr '[:upper:]' '[:lower:]')@betting.com" \
    '{operatorId: $operatorId, email: $email, name: "Lost Confirmation", jurisdiction: "se"}')")
await_sql "registration of $customer" "SELECT status FROM customer.customer WHERE id = '$customer'" "APPROVED"
bet=$(post_created "$WAGERING_URL/api/placement" "$(jq -n --arg customerId "$customer" --arg raceId "$race" \
    '{customerId: $customerId, raceId: $raceId, stake: {amount: 5.00, currency: "USD"}, betType: "win"}')")
await_sql "placement of bet $bet" "SELECT placement_status FROM wagering.bet WHERE id = '$bet'" "APPROVED"
echo "    customer $customer, race $race, bet $bet"
expect_sql "bets on the race (only this one)" "SELECT count(*) FROM wagering.bet WHERE race_id = '$race'" "1"
expect_sql "customer balance before the payout" \
    "SELECT sum(balance) FROM wallet.account WHERE foreign_id = '$customer'" "245.00" # 250.00 bonus - 5.00 stake

step "Settle the race as a win and stop the wagering service at once"
status=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$WAGERING_URL/api/settlement/$race" \
    -H "Content-Type: application/json" -d '{"outcome": "win"}')
kill "$pid"
wagering_stopped=1
[[ "$status" == "200" ]] || fail "settlement of race $race: expected 200, got $status"
for ((i = 0; i < 60; i++)); do
    kill -0 "$pid" 2> /dev/null || break
    sleep 1
done
kill -0 "$pid" 2> /dev/null && fail "wagering (PID $pid) did not stop"
echo "    wagering stopped at $(date -u +%H:%M:%S) (graceful shutdown: its consumers left their groups)"
settlement=$(sql "SELECT id FROM wagering.outbox WHERE aggregate_type = 'settlement' AND aggregate_id = '$bet'")
payout=$(sql "SELECT payout FROM wagering.bet WHERE id = '$bet'")
[[ -n "$settlement" ]] || fail "no payout request in the wagering outbox for bet $bet"
echo "    settlement id $settlement, payout $payout"
saga_state=$(sql "SELECT state FROM wagering.saga WHERE id = '$bet' AND type = 'settlement'")
[[ "$saga_state" == "AWAITING_PAYOUT" ]] \
    || unsuccessful "the settlement is already $saga_state: the original confirmation was processed before wagering stopped"
echo "    ok: settlement saga after the shutdown = AWAITING_PAYOUT"

step "The wallet pays and confirms while wagering is down"
await_sql "payout transaction $settlement" "SELECT count(*) FROM wallet.transaction WHERE id = '$settlement'" "1"
original=""
for ((i = 0; i < 10; i++)); do
    original=$(records_of_settlement "$REPLY_TOPIC" | head -1)
    [[ -n "$original" ]] && break
done
[[ -n "$original" ]] || fail "no confirmation for $settlement on $REPLY_TOPIC"
IFS=$'\t' read -r original_partition original_offset _ original_entity original_status _ <<< "$original"
echo "    original confirmation: $REPLY_TOPIC partition $original_partition, offset $original_offset"
expect "original confirmation: bet (payload entityId)" "$original_entity" "$bet"
expect "original confirmation: status" "$original_status" "approved"
first_request=$(records_of_settlement "$REQUEST_TOPIC" | head -1)
[[ -n "$first_request" ]] || fail "no payout request for $settlement on $REQUEST_TOPIC"
IFS=$'\t' read -r request_partition request_offset _ request_entity _ _ <<< "$first_request"
echo "    original payout request: $REQUEST_TOPIC partition $request_partition, offset $request_offset"
expect "original payout request: bet (payload entityId)" "$request_entity" "$bet"

step "Consumer group $GROUP on $REPLY_TOPIC before the reset"
await_group_state "Empty"
before=$(group_offsets)
echo "    partition current-offset log-end-offset:"
sed 's/^/      /' <<< "$before"
committed=$(awk -v p="$original_partition" '$1 == p { print $2 }' <<< "$before")
[[ "$committed" == "-" ]] && committed=0
((committed <= original_offset)) \
    || unsuccessful "the group's committed offset $committed on partition $original_partition is past the original confirmation ($original_offset): it was consumed before wagering stopped"
# Everything the reset would skip: records at or after each partition's committed offset
skipped=$(records "$REPLY_TOPIC" | OFFSETS="$before" awk -F'\t' '
    BEGIN { n = split(ENVIRON["OFFSETS"], lines, "\n"); for (i = 1; i <= n; i++) { split(lines[i], f, " ");
            c[f[1]] = (f[2] == "-" ? 0 : f[2]) } }
    ($1 in c) && $2 >= c[$1]')
echo "    records the reset would skip:"
sed 's/^/      /' <<< "${skipped:-(none)}"
unrelated=$(awk -F'\t' -v id="$settlement" '$3 != id' <<< "$skipped" | grep -c . || true)
[[ "$unrelated" == "0" ]] \
    || fail "the reset would skip $unrelated record(s) of other settlements; not moving the offsets (environment not isolated)"

echo
echo "    ****************************************************************************************"
echo "    WARNING: moving consumer group '$GROUP' on '$REPLY_TOPIC' to the latest offsets."
echo "    Wagering will never process the confirmation(s) skipped above. Only this demo's settlement"
echo "    ($settlement) is affected; no database contents change."
echo "    ****************************************************************************************"
kafka kafka-consumer-groups.sh --group "$GROUP" --topic "$REPLY_TOPIC" --reset-offsets --to-latest --execute \
    | sed 's/^/    /'
after=$(group_offsets)
echo "    after the reset (partition current-offset log-end-offset):"
sed 's/^/      /' <<< "$after"
committed=$(awk -v p="$original_partition" '$1 == p { print $2 }' <<< "$after")
((committed > original_offset)) \
    || fail "after the reset the committed offset $committed on partition $original_partition doesn't skip offset $original_offset"
echo "    ok: committed offset $committed on partition $original_partition skips the original confirmation"

step "Start the wagering service again"
start_wagering || fail "wagering did not start within 120s; see .log/betting-wagering.log"
wagering_stopped=0
echo "    wagering started: PID $new_pid (not managed by run-all.sh)"
await_group_state "Stable"
echo "    consumer group $GROUP is Stable again (consumers rejoined)"
expect_sql "settlement saga after the restart (original confirmation skipped)" \
    "SELECT state FROM wagering.saga WHERE id = '$bet' AND type = 'settlement'" "AWAITING_PAYOUT"
expect_sql "re-sends so far" "SELECT attempts FROM wagering.saga WHERE id = '$bet' AND type = 'settlement'" "0"

step "Wait past the settlement deadline for the reaper to re-send the payout request"
echo "    deadline: $(sql "SELECT deadline FROM wagering.saga WHERE id = '$bet' AND type = 'settlement'")"
await_sql "settlement saga of bet $bet" \
    "SELECT state FROM wagering.saga WHERE id = '$bet' AND type = 'settlement'" "PAID"
echo "    PAID at $(date -u +%H:%M:%S) after $(sql "SELECT attempts FROM wagering.saga WHERE id = '$bet' AND type = 'settlement'") re-send(s)"

step "Assertions"
expect_sql "settlement saga" "SELECT state FROM wagering.saga WHERE id = '$bet' AND type = 'settlement'" "PAID"
expect_sql "settled by a re-sent request (attempts > 0)" \
    "SELECT CASE WHEN attempts > 0 THEN 'yes' ELSE 'no' END FROM wagering.saga
     WHERE id = '$bet' AND type = 'settlement'" "yes"
expect_sql "bet settled" \
    "SELECT CASE WHEN settled AND settlement_status = 'APPROVED' THEN 'settled' ELSE 'open' END
     FROM wagering.bet WHERE id = '$bet'" "settled"
requests=$(records_of_settlement "$REQUEST_TOPIC")
echo "    payout requests for $settlement on $REQUEST_TOPIC (partition offset eventId entityId status detail):"
sed 's/^/      /' <<< "$requests"
resent=$(awk -F'\t' -v p="$request_partition" -v o="$request_offset" '!($1 == p && $2 == o)' <<< "$requests" | head -1)
[[ -n "$resent" ]] || fail "no re-sent payout request with settlement id $settlement on $REQUEST_TOPIC"
IFS=$'\t' read -r _ _ resent_event resent_entity _ resent_detail <<< "$resent"
expect "re-sent payout request: settlement id (payload eventId)" "$resent_event" "$settlement"
expect "re-sent payout request: bet (payload entityId)" "$resent_entity" "$bet"
echo "    re-sent payout request detail: $resent_detail"
confirmations=$(records_of_settlement "$REPLY_TOPIC")
echo "    confirmations for $settlement on $REPLY_TOPIC (partition offset eventId entityId status detail):"
sed 's/^/      /' <<< "$confirmations"
subsequent=$(awk -F'\t' -v p="$original_partition" -v o="$original_offset" '!($1 == p && $2 == o)' \
    <<< "$confirmations" | head -1)
[[ -n "$subsequent" ]] || fail "no confirmation other than the original at partition $original_partition, offset $original_offset"
IFS=$'\t' read -r subsequent_partition subsequent_offset _ subsequent_entity subsequent_status _ <<< "$subsequent"
expect "subsequent confirmation: bet (payload entityId)" "$subsequent_entity" "$bet"
expect "subsequent confirmation: status" "$subsequent_status" "approved"
echo "    ok: original confirmation $original_partition/$original_offset and subsequent confirmation" \
    "$subsequent_partition/$subsequent_offset are distinct records (partition/offset)"
expect_sql "payout transactions with the settlement id" \
    "SELECT count(*) FROM wallet.transaction WHERE id = '$settlement'" "1"
expect_sql "payout transactions for the customer" \
    "SELECT count(*) FROM wallet.transaction t JOIN wallet.transaction_item ti ON ti.transaction_id = t.id
     JOIN wallet.account a ON a.id = ti.account_id
     WHERE a.foreign_id = '$customer' AND t.transaction_type = 'bet-wager-payout'" "1"
expected_balance=$(sql "SELECT (245.00 + $payout)::DECIMAL(19,2)")
expect_sql "customer balance (credited once)" \
    "SELECT sum(balance) FROM wallet.account WHERE foreign_id = '$customer'" "$expected_balance"

echo
echo "DEMO PASSED (customer $customer, bet $bet, settlement $settlement, payout $payout)"
echo "The wagering service started by this script (PID $new_pid) is not managed by run-all.sh; stop it with: kill $new_pid"
