#!/usr/bin/env bash
# Uses the shared folder's page in PiKVM's web interface in a real Chrome, with PiKVM's own server behind it
set -euo pipefail
cd "$(dirname "$0")/.."
RUN=/tmp/pocketkvm-test
VENV=testing/.kvmd/page-venv
[ -x "$VENV/bin/python" ] || { python3 -m venv "$VENV" && "$VENV/bin/pip" -q install playwright; }
trap 'testing/up.sh down' EXIT
testing/up.sh
rm -rf "${RUN:?}/mtp/share/"* "$RUN/sys/kernel/config/usb_gadget/kvmd/configs/c.1/ffs.usb0"
SHARE=$RUN/mtp/share PROFILE=$RUN/sys/kernel/config/usb_gadget/kvmd/configs/c.1 "$VENV/bin/python" testing/test_page.py
