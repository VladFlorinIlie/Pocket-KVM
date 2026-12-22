#!/usr/bin/env bash
# Runs the integration tests against PiKVM's real server code, then stops it.
set -euo pipefail
cd "$(dirname "$0")/.."
KVMD_TEST_PORTS=4 testing/up.sh
trap 'testing/up.sh down' EXIT
KVMD_TEST_URL=http://localhost:8080 KVMD_TEST_TLS_URL=https://localhost:8443 \
    ./gradlew :core:test --tests 'dev.pocketkvm.core.KvmdIntegrationTest' "$@"
# Without the server the tests are skipped, which would look like success
if grep -q '<skipped' core/build/test-results/test/TEST-dev.pocketkvm.core.KvmdIntegrationTest.xml; then
    echo "Some integration tests were skipped" >&2
    exit 1
fi
