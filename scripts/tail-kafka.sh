#!/usr/bin/env bash

set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."

case "$(uname -s)" in
    MINGW*|MSYS*)
        export MSYS_NO_PATHCONV=1
        ;;
esac

if [[ $# -gt 0 ]]; then
    topic="$1"
else
    topics=$(docker compose exec -T kafka \
        /opt/kafka/bin/kafka-topics.sh \
        --bootstrap-server kafka:29092 \
        --list)

    if [[ -z "$topics" ]]; then
        echo "No Kafka topics available."
        exit 1
    fi

    echo "Select Kafka topic:"
    PS3="Topic: "

    select topic in $topics "Exit"; do
        case "$topic" in
            Exit)
                exit 0
                ;;
            "")
                echo "Invalid selection."
                ;;
            *)
                break
                ;;
        esac
    done
fi

echo "Consuming topic: $topic"

docker compose exec kafka \
    /opt/kafka/bin/kafka-console-consumer.sh \
    --bootstrap-server kafka:29092 \
    --topic "$topic" \
    --from-beginning \
    --property print.key=true \
    --property print.timestamp=true \
    --property print.partition=true \
    --property print.offset=true