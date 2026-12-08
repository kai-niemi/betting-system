#!/bin/bash

profiles="${1:-docker}"
service=betting-wallet

source "$(dirname "${BASH_SOURCE[0]}")/run.sh"
