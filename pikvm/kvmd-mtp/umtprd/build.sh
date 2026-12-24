#!/bin/bash
# Builds the MTP program for every PiKVM, and the archive for it. On Debian or Ubuntu it needs:
#   apt install git make gcc gcc-arm-linux-gnueabihf gcc-aarch64-linux-gnu
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
out="${1:-$here/../../../build/kvmd-mtp}"
version=2727e7879cb093a79c6b69aadb07189f5ee3a24e

mkdir -p "$out"
out="$(cd "$out" && pwd)"
work="$(mktemp -d)"
git clone -q https://github.com/viveris/uMTP-Responder "$work/src"
git -C "$work/src" checkout -q "$version"
git -C "$work/src" apply "$here/fixes.patch"

pack="$work/kvmd-mtp"
mkdir -p "$pack/bin"
cp -r "$here"/../{extras,kvmd-mtp-ctl,kvmd-mtp-web,kvmd-mtp-guard,kvmd-mtp.service,kvmd-mtp-web.service,kvmd-mtp-guard.service,kvmd-mtp-button.path,kvmd-mtp-button.service,umtprd.conf,sysusers.conf,tmpfiles.conf,images-in-memory.mount,env,install.sh,uninstall.sh,README.md} "$pack/"
chmod 755 "$pack"/{install.sh,uninstall.sh,kvmd-mtp-ctl,kvmd-mtp-web,kvmd-mtp-guard} # Windows forgets that these are programs
cp "$work/src/LICENSE" "$pack/LICENSE.umtprd"
for target in armv7:arm-linux-gnueabihf-gcc aarch64:aarch64-linux-gnu-gcc x86_64:gcc; do
	make -C "$work/src" clean > /dev/null
	# Static, because PiKVM may have another C library.
	make -C "$work/src" CC="${target#*:}" CFLAGS="-I./inc -Wall -O2" LDFLAGS="-static -s" > /dev/null
	install -m755 "$work/src/umtprd" "$pack/bin/umtprd-${target%%:*}"
done
tar -C "$work" --owner=0 --group=0 -czf "$out/kvmd-mtp.tar.gz" kvmd-mtp
echo "$out/kvmd-mtp.tar.gz"
