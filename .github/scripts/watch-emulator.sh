#!/bin/bash
# Runs a command and stops it when the emulator no longer answers, as a frozen one would block the runner until the
# job times out.

"$@" &
command=$!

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
# Only the watcher itself has the output of the step, as 3. A leftover sleep would keep it open.
watch_emulator 3>&1 > /dev/null 2>&1 < /dev/null &
watcher=$!

wait "$command"
status=$?
kill "$watcher" 2> /dev/null
exit "$status"
