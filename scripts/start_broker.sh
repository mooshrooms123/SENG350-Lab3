#!/bin/bash
# start_broker.sh
# Starts the broker on THIS computer. Run it on the computer named BROKER_HOST in scripts/lab.cfg.
#   ./scripts/start_broker.sh
cd "$(dirname "$0")/.."
java -jar broker/build/libs/broker.jar "$@"
