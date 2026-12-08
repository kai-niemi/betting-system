#!/usr/bin/env bash

set -euo pipefail

cd "$(dirname "$0")/.."

case "$(uname -s)" in
    MINGW*|MSYS*)
        export MSYS_NO_PATHCONV=1
        ;;
esac

echo "WARNING: This will destroy all database and Kafka data."
echo "All application services must be stopped."

read -r -p "Continue? [y/N] " confirm
[[ "$confirm" == [yY] ]] || exit 0

#
# Destructive commands below
#

docker compose down -v --remove-orphans

rm -rf .tmp/kafka-streams

docker compose up -d --wait cockroachdb kafka
docker compose run --rm --no-deps cockroach-init
scripts/create-topics.sh

docker compose ps

echo "Infrastructure reset complete."