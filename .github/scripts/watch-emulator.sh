#!/bin/bash
# Runs a command and stops it when the emulator no longer answers, as a frozen one would block the runner until the
# job times out.

"$@" &
command=$!

watch_emulator() {
    local misses=0
    while sleep 30; do
        if timeout 20 adb shell true; then
            misses=0
        elif (( ++misses == 4 )); then
            echo "::error::The emulator stopped answering" >&3
            kill "$command"
            sleep 30
            kill -KILL "$command"
            return
        fi
    done
}
# A leftover sleep must not keep the output of the step open.
watch_emulator 3>&1 > /dev/null 2>&1 < /dev/null &
watcher=$!

wait "$command"
status=$?
kill "$watcher" 2> /dev/null
exit "$status"
