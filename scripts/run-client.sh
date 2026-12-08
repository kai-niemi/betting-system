#!/bin/bash

profiles="${1:-docker}"
service=betting-client

source "$(dirname "${BASH_SOURCE[0]}")/run.sh"
