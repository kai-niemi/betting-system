#!/usr/bin/env bash

set -euo pipefail

open_url() {
    case "$(uname -s)" in
        MINGW*|MSYS*|CYGWIN*)
            start "" "$1"
            ;;
        Darwin*)
            open "$1"
            ;;
        Linux*)
            xdg-open "$1"
            ;;
        *)
            echo "Unsupported platform" >&2
            return 1
            ;;
    esac
}

open_url "http://localhost:8090"
open_url "http://localhost:8091"
open_url "http://localhost:8091"
open_url "http://localhost:8092"
open_url "http://localhost:8080"