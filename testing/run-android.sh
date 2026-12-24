#!/usr/bin/env bash
# Runs the Android app against PiKVM's real server code, once with the add-on and once without it
set -euo pipefail
cd "$(dirname "$0")/.."
trap 'testing/up.sh down' EXIT
for addon in yes no; do
    echo "=== add-on: $addon"
    export KVMD_TEST_ADDON=$addon
    testing/up.sh
    KVMD_TEST_URL=http://localhost:8080 ./gradlew -q :android:testDebugUnitTest --rerun --tests 'dev.pocketkvm.ServerTest'
    if grep -q '<skipped' android/build/test-results/testDebugUnitTest/TEST-dev.pocketkvm.ServerTest.xml; then echo "skipped" >&2; exit 1; fi
done
