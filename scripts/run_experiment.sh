#!/bin/bash
# run_experiment.sh
# Runs ONE benchmark run from ONE terminal. It SSHes into the lab computers listed in scripts/lab.cfg,
# starts everything in the right order, waits for the buses to finish, stops everything,
# and then calculates the 4 metrics.
#
# Run it from any lab computer (or unix.engr.uvic.ca), inside the project folder:
#   ./scripts/run_experiment.sh 10 run1
#   ./scripts/run_experiment.sh 50 run1
#   ./scripts/run_experiment.sh 100 run1
#   ./scripts/run_experiment.sh 100 burst --interval 0      (peak burst: send as fast as possible)
#
# Arguments: <number of buses> <run label> [any extra bus options]
# Results go to results/<N>buses_<label>/ and one summary line is added to results/all_runs.csv
#
# Needs passwordless SSH between lab computers (only once, see the README).

cd "$(dirname "$0")/.."
PROJECT=$(pwd)
source scripts/lab.cfg

if [ -z "$1" ]; then
    echo "Usage: ./scripts/run_experiment.sh <numBuses> [label] [extra bus options]"
    exit 1
fi
N=$1
LABEL=${2:-run1}
shift
shift
EXTRA="$*"

OUT="results/${N}buses_${LABEL}"

# check the screenshot pool exists before we start anything
if ! ls "$POOL"/*.jpg > /dev/null 2>&1; then
    echo "No screenshots in $POOL/. Make them first, for example:"
    echo "  ./scripts/xvfb_camera.sh java ImageGenerator.java $POOL 100 250"
    exit 1
fi

# start fresh: old results for this run and the old stored images
rm -rf "$OUT" storage
mkdir -p "$OUT"

SSH="ssh -o StrictHostKeyChecking=no -o BatchMode=yes"

# Runs a command on a computer. If the computer is this one (or "localhost"), runs it here without SSH.
run_on() {
    local host=$1
    local command=$2
    if [ "$host" = "localhost" ] || [ "$host" = "$(hostname)" ] || [ "$host" = "$(hostname -s)" ]; then
        bash -c "$command"
    else
        $SSH "$host" "$command"
    fi
}

# Starts a program in the background on a computer. Its output goes to $OUT/<name>.log
# and its process id to $OUT/<name>.pid so we can stop it later.
start_on() {
    local host=$1
    local name=$2
    local command=$3
    # "cd ...;" then "nohup ... &" on its own, so the background process is java itself (not a wrapper shell).
    # That way the pid we save is java's, and the SSH connection doesn't stay open waiting for it.
    run_on "$host" "cd '$PROJECT'; nohup $command > '$OUT/$name.log' 2>&1 < /dev/null & echo \$! > '$PROJECT/$OUT/$name.pid'"
}

# Stops a program with a normal kill (SIGTERM). Java runs the same shutdown code as Ctrl+C,
# so it unregisters and saves its CSV. (Ctrl+C style SIGINT is ignored by programs started in the background.)
stop_on() {
    local host=$1
    local name=$2
    run_on "$host" "kill \$(cat '$PROJECT/$OUT/$name.pid') 2>/dev/null"
}

read -ra BUS_LIST <<< "$BUS_HOSTS"
read -ra DISPLAY_LIST <<< "$DISPLAY_HOSTS"

echo "=== Experiment: $N buses, label $LABEL ==="
echo "Broker: $BROKER_HOST   OCC: $OCC_HOST   Displays: ${DISPLAY_LIST[*]}   Bus computers: ${BUS_LIST[*]}"

# ---- 1. record the setup of every computer (the report needs cores and memory) ----
{
    echo "buses=$N interval=$INTERVAL count=$COUNT mix=$MIX threadpool=$THREADPOOL warmup=$WARMUP extra=$EXTRA"
    for host in $BROKER_HOST $OCC_HOST "${DISPLAY_LIST[@]}" "${BUS_LIST[@]}"; do
        run_on "$host" 'echo "$(hostname): $(nproc) cores, $(free -h | awk "/Mem:/{print \$2}") memory"'
    done
} | sort -u > "$OUT/setup.txt"
cat "$OUT/setup.txt"

# ---- 2. start the broker, the OCC server and the 2 display stations ----
echo "Starting broker..."
start_on "$BROKER_HOST" broker "java -jar broker/build/libs/broker.jar"
sleep 3

echo "Starting OCC server..."
start_on "$OCC_HOST" occ "java -jar occ/build/libs/occ.jar --broker $BROKER_HOST --results $OUT --quiet --Ice.ThreadPool.Server.Size=$THREADPOOL"

echo "Starting display stations..."
start_on "${DISPLAY_LIST[0]}" station1 "java -jar display/build/libs/display.jar --name station1 --broker $BROKER_HOST --headless --save $OUT/station1"
start_on "${DISPLAY_LIST[1]:-${DISPLAY_LIST[0]}}" station2 "java -jar display/build/libs/display.jar --name station2 --broker $BROKER_HOST --headless --save $OUT/station2"
sleep 4

# ---- 3. start the buses, split evenly across the bus computers ----
# every bus waits until the broker says all N buses have registered, then they all begin together
# (we don't use a shared clock time because the lab computers' clocks are minutes apart)
HOSTS=${#BUS_LIST[@]}
NEXT_ID=1
LAUNCHED=0
for i in "${!BUS_LIST[@]}"; do
    host=${BUS_LIST[$i]}
    # e.g. 50 buses on 6 computers: the first 2 get 9, the rest get 8
    k=$(( N / HOSTS ))
    if [ "$i" -lt $(( N % HOSTS )) ]; then
        k=$(( k + 1 ))
    fi
    if [ "$k" -eq 0 ]; then
        continue
    fi
    first=$NEXT_ID
    last=$(( NEXT_ID + k - 1 ))
    NEXT_ID=$(( last + 1 ))

    echo "Starting buses $first-$last on $host"
    # names use the position in the list ($i) so they are unique even if a computer is listed twice
    start_on "$host" "buses_$i" "java -jar bus/build/libs/bus.jar --busIds $first-$last --broker $BROKER_HOST \
        --interval $INTERVAL --count $COUNT --mix $MIX --source pool:$POOL --warmup $WARMUP \
        --waitForBuses $N --results $OUT --doneFile $OUT/done_$i --quiet $EXTRA" &
    LAUNCHED=$(( LAUNCHED + 1 ))
done
wait   # wait for all the bus computers to finish starting

# ---- 4. wait for every bus program to finish ----
# give up after (time the run should take x 3) + 3 minutes, in case something hangs
LIMIT=$(( COUNT * INTERVAL * 3 / 1000 + 180 ))
echo "Waiting for $LAUNCHED bus programs to finish (giving up after $LIMIT s)..."
WAITED=0
while true; do
    DONE=$(ls "$OUT"/done_* 2> /dev/null | wc -l)
    if [ "$DONE" -ge "$LAUNCHED" ]; then
        break
    fi
    if [ "$WAITED" -ge "$LIMIT" ]; then
        echo "Timed out, only $DONE of $LAUNCHED finished. Check the $OUT/buses_*.log files."
        break
    fi
    sleep 5
    WAITED=$(( WAITED + 5 ))
    if [ $(( WAITED % 30 )) -eq 0 ]; then
        echo "  $WAITED s: $DONE of $LAUNCHED bus programs done"
    fi
done

# ---- 5. stop everything (the OCC writes its CSV when it stops) ----
echo "Stopping display stations, OCC and broker..."
stop_on "${DISPLAY_LIST[0]}" station1
stop_on "${DISPLAY_LIST[1]:-${DISPLAY_LIST[0]}}" station2
stop_on "$OCC_HOST" occ
sleep 4
stop_on "$BROKER_HOST" broker
# stop any bus program that timed out
for i in "${!BUS_LIST[@]}"; do
    [ -f "$OUT/buses_$i.pid" ] && stop_on "${BUS_LIST[$i]}" "buses_$i"
done
sleep 2

# double check: how many image files actually landed in ./storage
find storage -type f 2> /dev/null | wc -l > "$OUT/storage_file_count.txt"

# ---- 6. calculate the metrics ----
run_on "$OCC_HOST" "cd $PROJECT && python3 scripts/analyze.py $OUT"
