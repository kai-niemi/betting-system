#!/bin/bash

profiles="${1:-docker}"
service=betting-wagering

source "$(dirname "${BASH_SOURCE[0]}")/run.sh"
