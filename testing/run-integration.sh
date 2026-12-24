#!/usr/bin/env bash
# Runs the integration and end-to-end tests against PiKVM's real server code, then stops it.
set -euo pipefail
cd "$(dirname "$0")/.."
export XDG_RUNTIME_DIR=${KVMD_TEST_SOUND:-/tmp/pocketkvm-sound}
testing/sound.sh
KVMD_TEST_PORTS=4 testing/up.sh
trap 'testing/up.sh down; testing/sound.sh down' EXIT
KVMD_TEST_URL=http://localhost:8080 KVMD_TEST_TLS_URL=https://localhost:8443 \
    ./gradlew :core:test --rerun --tests 'dev.pocketkvm.core.KvmdIntegrationTest' :desktop:test --rerun --tests 'dev.pocketkvm.EndToEndTest' "$@"
# Without the server or the sound devices tests are skipped, which would look like success
for result in core/build/test-results/test/TEST-dev.pocketkvm.core.KvmdIntegrationTest.xml desktop/build/test-results/test/TEST-dev.pocketkvm.EndToEndTest.xml; do
    if grep -q '<skipped' "$result"; then
        echo "Some tests in $result were skipped" >&2
        exit 1
    fi
done
