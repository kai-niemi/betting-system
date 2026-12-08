#!/usr/bin/env bash

set -euo pipefail

cd "$(dirname "$0")/.."

case "$(uname -s)" in
    MINGW*|MSYS*)
        export MSYS_NO_PATHCONV=1
        ;;
esac

#
# Commands below
#

if ! command -v docker >/dev/null 2>&1; then
    echo "Docker CLI not found." >&2
    exit 1
fi

if ! docker info >/dev/null; then
    echo "Docker engine is not running or is inaccessible." >&2
    exit 1
fi

echo "Starting infrastructure..."
docker compose up -d --wait cockroachdb kafka

echo "Initializing databases..."
docker compose run --rm --no-deps cockroach-init

echo "Creating Kafka topics..."
scripts/create-topics.sh

echo "Infrastructure ready."