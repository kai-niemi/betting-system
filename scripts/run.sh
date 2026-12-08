#!/usr/bin/env bash

set -e

# Resolve project root
cd "$(dirname "${BASH_SOURCE[0]}")/.."

case "$(uname -s)" in
    MINGW*|MSYS*)
        export MSYS_NO_PATHCONV=1
        ;;
esac

args=()
if [ -n "$profiles" ]; then
  args+=(--profiles "$profiles")
fi
args+=("$@")

jarfile="$service/target/$service.jar"

if [ ! -f "$jarfile" ]; then
    ./mvnw clean install
fi

echo "Starting $service..."

java -jar "$jarfile" \
    --spring.profiles.active="$profiles" \
    "${args[@]}"
