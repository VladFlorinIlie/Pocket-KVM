#!/usr/bin/env bash
# Catches what unit tests can't see in a finished APK. Usage: scripts/check-apk.sh <apk>...
set -euo pipefail
SDK=${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' "$(dirname "$0")/../local.properties")}
TOOLS=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
for apk in "$@"; do
    echo "== $apk"
    "$TOOLS/apksigner" verify --print-certs "$apk" 2>/dev/null | grep "SHA-256 digest" | head -1
    # Newer phones load native code only when it is aligned to 16 KB
    "$TOOLS/zipalign" -c -P 16 4 "$apk"
    # WebRTC looks these up by name from native code, and crashes at start when the shrinker drops them
    dex=$(mktemp -d)
    unzip -qo "$apk" 'classes*.dex' -d "$dex"
    for c in org/jni_zero/JniZero org/webrtc/PeerConnectionFactory org/webrtc/H264EncoderFactory; do
        grep -qa "L$c;" "$dex"/*.dex || { echo "missing class $c" >&2; exit 1; }
    done
    rm -r "$dex"
done
