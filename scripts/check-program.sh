#!/usr/bin/env bash
# Checks that the finished Linux program can load its machine code, starts it, waits for its window, and closes it again. Fails if it crashes or never shows one.
# Usage: xvfb-run scripts/check-program.sh <program>
set -euo pipefail
export XDG_CONFIG_HOME=$(mktemp -d)
log=$(mktemp)
# A missing library would show only with the first picture or sound
timeout 60 "$1" --check-natives || { echo "Not all machine code loads" >&2; exit 1; }
"$1" > "$log" 2>&1 &
pid=$!
for i in $(seq 60); do
    sleep 1
    kill -0 $pid 2>/dev/null || { cat "$log"; echo "It ended after $i seconds" >&2; exit 1; }
    if xwininfo -root -tree | grep -q '"Pocket KVM"'; then
        sleep 3
        kill -0 $pid 2>/dev/null || { cat "$log"; echo "It ended right after showing its window" >&2; exit 1; }
        if grep -q "captured in composition\|UnsatisfiedLinkError" "$log"; then cat "$log"; exit 1; fi
        kill $pid
        echo "The window is there"
        exit 0
    fi
done
cat "$log"
echo "No window after a minute" >&2
kill $pid
exit 1
