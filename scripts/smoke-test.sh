#!/usr/bin/env bash
#
# Smoke test against the running demo (docker profile, default databases and topics).
# Start the infrastructure and the three services first; this script starts nothing and resets nothing.
#
#   register              -> customer APPROVED, welcome bonus booked
#   register (blocked MT) -> customer ROLLBACK, welcome bonus reversed
#   place a bet           -> APPROVED, wager booked
#   settle its race (win) -> bet settled, payout booked
#   README invariants in SQL
#
# Exits non-zero with a message on the first failure. Needs curl, jq and docker compose.

set -euo pipefail

cd "$(dirname "$0")/.."

CUSTOMER_URL=${CUSTOMER_URL:-http://localhost:8090}
WAGERING_URL=${WAGERING_URL:-http://localhost:8092}
WALLET_URL=${WALLET_URL:-http://localhost:8091}
TIMEOUT=${SMOKE_TIMEOUT:-90}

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
    echo "SMOKE FAILED: $*" >&2
    exit 1
}

step() {
    echo "--- $*"
}

for tool in curl jq docker; do
    command -v "$tool" > /dev/null || fail "$tool is not installed"
done

# One value from a query (first column of the first row)
sql() {
    docker compose exec -T cockroachdb cockroach sql --insecure --format=tsv -e "$1" 2> /dev/null \
        | sed -n '2p' | tr -d '\r'
}

# Polls a query until it returns the expected value, or fails after $TIMEOUT seconds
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
}

# POSTs JSON and prints the id at the end of the Location header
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

register() {
    local jurisdiction=$1
    post_created "$CUSTOMER_URL/api/customer/registration" "$(jq -n \
        --arg operatorId "$(generate_uuid | tr '[:upper:]' '[:lower:]')" \
        --arg email "smoke.$(generate_uuid | cut -c1-8 | tr '[:upper:]' '[:lower:]')@betting.com" \
        --arg jurisdiction "$jurisdiction" \
        '{operatorId: $operatorId, email: $email, name: "Smoke Test", jurisdiction: $jurisdiction}')"
}

step "Services are up"
for url in "$CUSTOMER_URL" "$WALLET_URL" "$WAGERING_URL"; do
    curl -sf -o /dev/null "$url/" || fail "$url is not answering; start the services (scripts/run-all.sh)"
done

step "Register a customer -> APPROVED with the welcome bonus"
customer=$(register se)
await_sql "registration of $customer" "SELECT status FROM customer.customer WHERE id = '$customer'" "APPROVED"
expect_sql "welcome bonus for $customer" \
    "SELECT sum(balance) FROM wallet.account WHERE foreign_id = '$customer'" "250.00"
expect_sql "bonus transaction for $customer" \
    "SELECT count(*) FROM wallet.transaction WHERE id = '$customer'" "1"

step "Register in a blocked jurisdiction (MT) -> ROLLBACK with the bonus reversed"
blocked=$(register mt)
await_sql "registration of $blocked" "SELECT status FROM customer.customer WHERE id = '$blocked'" "ROLLBACK"
await_sql "bonus reversal for $blocked" \
    "SELECT count(*) FROM wallet.transaction_item ti JOIN wallet.account a ON a.id = ti.account_id
     WHERE a.foreign_id = '$blocked'" "2"
expect_sql "balance after the reversal for $blocked" \
    "SELECT sum(balance) FROM wallet.account WHERE foreign_id = '$blocked'" "0.00"

step "Place a bet -> APPROVED with the wager booked"
race=$(sql "SELECT id FROM wagering.race WHERE outcome = 'PENDING' ORDER BY inserted_at LIMIT 1")
[[ -n "$race" ]] || fail "no open race in the wagering database"
bet=$(post_created "$WAGERING_URL/api/placement" "$(jq -n --arg customerId "$customer" --arg raceId "$race" \
    '{customerId: $customerId, raceId: $raceId, stake: {amount: 5.00, currency: "USD"}, betType: "win"}')")
await_sql "placement of bet $bet" "SELECT placement_status FROM wagering.bet WHERE id = '$bet'" "APPROVED"
expect_sql "wager transaction for bet $bet" "SELECT count(*) FROM wallet.transaction WHERE id = '$bet'" "1"
expect_sql "balance after the wager for $customer" \
    "SELECT sum(balance) FROM wallet.account WHERE foreign_id = '$customer'" "245.00" # 250.00 bonus - 5.00 stake

step "Settle the race as a win -> bet settled with the payout booked"
status=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$WAGERING_URL/api/settlement/$race" \
    -H "Content-Type: application/json" -d '{"outcome": "win"}')
[[ "$status" == "200" ]] || fail "settlement of race $race: expected 200, got $status"
await_sql "settlement of bet $bet" \
    "SELECT CASE WHEN settled AND settlement_status = 'APPROVED' THEN 'settled' ELSE 'open' END
     FROM wagering.bet WHERE id = '$bet'" "settled"
payout=$(sql "SELECT payout FROM wagering.bet WHERE id = '$bet'")
expected_balance=$(sql "SELECT (245.00 + $payout)::DECIMAL(19,2)")
expect_sql "balance after the payout for $customer" \
    "SELECT sum(balance) FROM wallet.account WHERE foreign_id = '$customer'" "$expected_balance"
expect_sql "payout transaction for $customer" \
    "SELECT count(*) FROM wallet.transaction t JOIN wallet.transaction_item ti ON ti.transaction_id = t.id
     JOIN wallet.account a ON a.id = ti.account_id
     WHERE a.foreign_id = '$customer' AND t.transaction_type = 'bet-wager-payout'" "1"

step "README invariants"
expect_sql "account balances sum to zero per currency" \
    "SELECT count(*) FROM (SELECT currency FROM wallet.account GROUP BY currency HAVING sum(balance) <> 0)" "0"
expect_sql "no customer account below zero" \
    "SELECT count(*) FROM wallet.account WHERE account_class = 'CUSTOMER' AND balance < 0" "0"
expect_sql "every transaction balances per currency" \
    "SELECT count(*) FROM (SELECT transaction_id FROM wallet.transaction_item
     GROUP BY transaction_id, currency HAVING sum(amount) <> 0)" "0"
expect_sql "no approved bet without a wager transaction" \
    "SELECT count(*) FROM wagering.bet b WHERE b.placement_status = 'APPROVED'
     AND NOT EXISTS (SELECT 1 FROM wallet.transaction t WHERE t.id = b.id)" "0"

echo "SMOKE PASSED (customer $customer, blocked $blocked, bet $bet, race $race, payout $payout)"
