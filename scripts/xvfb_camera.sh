#!/bin/bash
# xvfb_camera.sh
# Based on the run_bus_camera.sh script from the professor (DEPLOYED-OK.zip).
# Starts a virtual screen (Xvfb) with firefox and xeyes on it, then runs whatever command you give it
# with that screen, so screenshots work over plain SSH. Stops the virtual screen when the command ends.
#
# Changes from the professor's version:
#   - ONE virtual screen per computer instead of one per bus (100 firefox windows would eat the CPU)
#   - runs any command, not just one screenshot
#   - smaller screen (1280x720) so images are cheaper to capture and send
#
# Examples:
#   ./scripts/xvfb_camera.sh java ImageGenerator pool 100 250       (make the benchmark screenshot pool)
#   ./scripts/xvfb_camera.sh java -jar bus/build/libs/bus.jar --busIds 1-20 --source live ...
cd "$(dirname "$0")/.."

DISPLAY_NUM=${DISPLAY_NUM:-99}
SIZE=${SIZE:-1280x720x24}

# kill any old virtual screen on this number
pkill -f "Xvfb :$DISPLAY_NUM" 2>/dev/null

Xvfb :$DISPLAY_NUM -screen 0 $SIZE -ac > /dev/null 2>&1 &
XVFB_PID=$!
export DISPLAY=":$DISPLAY_NUM"

# wait for the virtual screen to start
sleep 3

# put something on the screen so the screenshots aren't just black
xeyes > /dev/null 2>&1 &
firefox > /dev/null 2>&1 &
sleep 5

# run the command we were given
"$@"

# clean up
kill $XVFB_PID 2>/dev/null
