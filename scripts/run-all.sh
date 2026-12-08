#!/usr/bin/env bash

set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."

profiles="${1:-docker}"
logdir=".log"

mkdir -p "$logdir"

pids=()

cleanup() {
    echo "Stopping services..."

    for pid in "${pids[@]}"; do
        kill "$pid" 2>/dev/null || true
    done

    wait || true
}

trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

start_service() {
    local service="$1"
    local jarfile="$service/target/$service.jar"
    local logfile="$logdir/$service.log"

    echo "Starting $service..."

    java -jar "$jarfile" \
        --spring.profiles.active="$profiles" \
        > "$logfile" 2>&1 &

    pids+=("$!")

    echo "  PID: $!"
    echo "  Log: $logfile"
}

echo "Building project..."
./mvnw package -DskipTests

start_service betting-customer
start_service betting-wallet
start_service betting-wagering

echo
echo "Services launched:"
echo "  Customer:  http://localhost:8090"
echo "  Wallet:    http://localhost:8091"
echo "  Wagering:  http://localhost:8092"
echo
echo "Press Ctrl+C to stop all services."

wait