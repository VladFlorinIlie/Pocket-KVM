#!/usr/bin/env bash
# Connects the app to one PiKVM of each kind, with PiKVM's own configuration for it: from a V0 without a virtual drive or H.264 to a V4 Plus.
# The last one again as it comes, without the add-on.
set -euo pipefail
cd "$(dirname "$0")/.."
trap 'testing/up.sh down' EXIT
for model in "${@:-v0-hdmiusb-rpi3 v1-hdmi-zero2w v2-hdmiusb-rpi4 v2-hdmi-zero2w v3-hdmi-rpi4 v4plus-hdmi-rpi4 v4plus-hdmi-rpi4:no}"; do
    for m in $model; do
        echo "=== $m"
        export KVMD_TEST_ADDON=yes
        [[ "$m" != *:no ]] || KVMD_TEST_ADDON=no
        m=${m%:no}
        KVMD_TEST_MODEL=$m testing/up.sh
        KVMD_TEST_URL=http://localhost:8080 KVMD_TEST_MODEL=$m ./gradlew -q :desktop:test --rerun --tests 'dev.pocketkvm.ModelsTest'
        if grep -q '<skipped' desktop/build/test-results/test/TEST-dev.pocketkvm.ModelsTest.xml; then echo "skipped" >&2; exit 1; fi
    done
done
