#!/usr/bin/env bash

set -euo pipefail

cd "$(dirname "$0")/.."

case "$(uname -s)" in
    MINGW*|MSYS*)
        export MSYS_NO_PATHCONV=1
        ;;
esac

echo "WARNING: This will destroy all Kafka data."
echo "All application services must be stopped."

read -r -p "Continue? [y/N] " confirm
[[ "$confirm" == [yY] ]] || exit 0

#
# Destructive commands below
#

docker compose stop kafka
docker compose rm -f kafka
docker volume rm betting_kafka-data
docker compose up -d --wait kafka
scripts/create-topics.sh
