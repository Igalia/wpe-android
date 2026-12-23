#!/bin/bash
# Runs a command and keeps the device log in logcat.txt meanwhile. Stops the command when the emulator no longer
# answers, as a frozen one would block the runner until the job times out.

connection_lost="--------- lost the connection to the device"

# A new process ID of adbd means that only the adb service of the device restarted. An uptime that grew by less than the
# time in between means that the whole device did.
device_state() {
    timeout 20 adb shell 'echo "adbd is process $(pidof adbd), Android is up for $(cut -d " " -f 1 /proc/uptime) s"' \
        || echo "no answer"
}

# The log ends when the device drops the connection. The next one starts with what the device still holds, so it has
# the lines that were lost, with the crash of adbd if there was one.
record_log() {
    local child
    # Without this, the adb that the loop waits for would go on after it.
    trap 'kill "$child" 2> /dev/null; exit' TERM
    while true; do
        adb logcat -v threadtime &
        child=$!
        wait "$child"
        echo "$connection_lost at $(date '+%m-%d %T'); the log starts again with what the device still holds"
        sleep 1
        adb wait-for-device &
        child=$!
        wait "$child"
    done
}

watch_emulator() {
    local misses=0
    while sleep 30 3>&-; do
        if timeout 20 adb shell true 3>&-; then
            misses=0
        elif (( ++misses == 4 )); then
            echo "::error::The emulator stopped answering" >&3
            kill "$command"
            sleep 30 3>&-
            kill -KILL "$command"
            return
        fi
    done
}

timeout 20 adb logcat -G 16M
timeout 20 adb logcat -c
state_before=$(device_state)
SECONDS=0
record_log > logcat.txt 2>&1 < /dev/null &
recorder=$!

"$@" &
command=$!

# Only the watcher itself has the output of the step, as 3. A leftover sleep would keep it open.
watch_emulator 3>&1 > /dev/null 2>&1 < /dev/null &
watcher=$!

wait "$command"
status=$?
kill "$watcher" 2> /dev/null
wait "$watcher" 2> /dev/null

# The runner stops the emulator right after this script, and with it goes the reason for a lost connection.
if (( status != 0 )); then
    timeout 20 adb devices -l
    timeout 60 adb wait-for-device
    echo "Before the command: $state_before"
    echo "$SECONDS s later: $(device_state)"
    # Give the recorder time to start the log again and get the lines that were lost.
    sleep 5
    echo "Connections lost meanwhile: $(grep -c -e "$connection_lost" logcat.txt)"
    echo "The last messages of the adb server:"
    tail -n 20 "${TMPDIR:-/tmp}/adb.$(id -u).log"
    echo "The crashes that the device recorded:"
    timeout 20 adb logcat -d -b crash
fi
kill "$recorder" 2> /dev/null
exit "$status"
