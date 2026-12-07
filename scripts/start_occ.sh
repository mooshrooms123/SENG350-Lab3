#!/bin/bash
# start_occ.sh
# Starts the OCC (Operations Control Center) server on THIS computer.
# It registers itself with the broker, so it can run on any computer.
#   ./scripts/start_occ.sh
#   ./scripts/start_occ.sh --Ice.ThreadPool.Server.Size=12
cd "$(dirname "$0")/.."
source scripts/lab.cfg
java -jar occ/build/libs/occ.jar --broker "$BROKER_HOST" "$@"
