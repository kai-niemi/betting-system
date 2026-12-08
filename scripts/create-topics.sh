#!/usr/bin/env bash

# Creates the saga topics before any service or changefeed starts. Otherwise the first changefeed write
# auto-creates a topic with the broker defaults (1 partition, cleanup.policy=delete), the services'
# NewTopic beans then only add partitions (they don't change the config of an existing topic), and the
# changefeed resends its first batch after the partition change. Keep in line with the NewTopic beans in
# betting-customer and betting-wagering's KafkaConfiguration. Existing topics are left as they are.

set -euo pipefail

cd "$(dirname "$0")/.."

case "$(uname -s)" in
    MINGW*|MSYS*)
        export MSYS_NO_PATHCONV=1
        ;;
esac

# topic partitions cleanup.policy
topics=(
    "registration 3 compact"
    "wallet-registration 3 compact"
    "wagering-registration 3 compact"
    "registration-replies 3 delete"
    "placement 1 delete"
    "wallet-placement 3 compact"
    "customer-placement 3 compact"
    "placement-replies 3 delete"
    "settlement 1 delete"
    "wallet-settlement 3 compact"
)

for entry in "${topics[@]}"; do
    read -r name partitions policy <<< "$entry"
    docker compose exec -T kafka \
        /opt/kafka/bin/kafka-topics.sh \
        --bootstrap-server kafka:29092 \
        --create --if-not-exists \
        --topic "$name" \
        --partitions "$partitions" \
        --config cleanup.policy="$policy"
done

echo "Kafka topics ready."
