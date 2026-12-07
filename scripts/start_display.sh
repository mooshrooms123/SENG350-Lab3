#!/bin/bash
# start_display.sh
# Starts one operator display station on THIS computer (opens the window).
#   ./scripts/start_display.sh station1
#   ./scripts/start_display.sh station2
cd "$(dirname "$0")/.."
source scripts/lab.cfg
NAME=${1:-station1}
shift
java -jar display/build/libs/display.jar --name "$NAME" --broker "$BROKER_HOST" "$@"
