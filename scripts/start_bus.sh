#!/bin/bash
# start_bus.sh
# Starts ONE bus on THIS computer, taking live screenshots of this computer's screen.
# Used for the video demo (one terminal per bus). Stop it with Ctrl+C.
#   ./scripts/start_bus.sh 5
#   ./scripts/start_bus.sh 5 --interval 500
cd "$(dirname "$0")/.."
source scripts/lab.cfg
if [ -z "$1" ]; then
    echo "Usage: ./scripts/start_bus.sh <busId> [more options]"
    exit 1
fi
BUS_ID=$1
shift
java -jar bus/build/libs/bus.jar --busId "$BUS_ID" --broker "$BROKER_HOST" --source live --results "results/demo" "$@"
