#!/bin/bash
# Sends the patched MTP program random messages and stops at the first memory error, leak or file outside the folder.
# Usage: fuzz.sh [first seed] [rounds]     Needs gcc and git. Not as root, since the messages also delete files.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
[ "$(id -u)" != 0 ] || { echo "Not as root, please" >&2; exit 1; }
version="$(sed -n 's/^version=//p' "$here/build.sh")"
work="$(mktemp -d)"
git clone -q https://github.com/viveris/uMTP-Responder "$work/src"
git -C "$work/src" checkout -q "$version"
git -C "$work/src" apply "$here/fixes.patch"
cd "$work"
mapfile -t files < <(find src/src -name '*.c' ! -name umtprd.c)
gcc -g -O1 -fsanitize=address,undefined -fno-sanitize-recover=undefined -fno-omit-frame-pointer -Isrc/inc -o fuzz "$here/fuzz.c" "${files[@]}" -lpthread -lrt
mkdir -p run/share
chmod a-w run # As on PiKVM, or a message could delete the folder itself
cat > fuzz.conf <<C
storage "$work/run/share" "S" "rw"
manufacturer "G"
product "P"
serial "1"
firmware_version "1.0"
mtp_extensions "microsoft.com: 1.0; android.com: 1.0;"
interface "MTP"
usb_functionfs_mode 1
C
first="${1:-1}"
for ((seed = first; seed < first + ${2:-3}; seed++)); do
	if ! timeout 900 ./fuzz "$seed" 200000 fuzz.conf "$work/run/share" > log.txt 2>&1 < /dev/null; then
		grep -a -A 30 "ERROR: \|runtime error" log.txt | head -60 || tail -5 log.txt
		echo "Seed $seed failed. Everything is in $work" >&2
		exit 1
	fi
	if [ "$(ls -A run)" != share ]; then
		echo "Seed $seed got out of the folder: $(ls -A run)" >&2
		exit 1
	fi
	echo "Seed $seed: fine"
done
