#!/bin/bash
# Prepares a PiKVM for Pocket KVM: the shared folder, a switch for everything on the USB port, and a place in memory for images. Run as root from the unpacked folder. Running it again updates it.
set -euo pipefail
cd "$(dirname "$0")"

fail() {
	echo "$*" >&2
	exit 1
}

[ "$(id -u)" = 0 ] || fail "Run this as root"
case "$(uname -m)" in
	armv7l) arch=armv7 ;;
	aarch64) arch=aarch64 ;;
	x86_64) arch=x86_64 ;;
	*) fail "Not made for this processor: $(uname -m)" ;;
esac
[ -f "bin/umtprd-$arch" ] || fail "bin/umtprd-$arch is missing. Take the finished archive, or see umtprd/build.sh"
for tool in setpriv unshare systemd-sysusers; do
	command -v "$tool" > /dev/null || fail "$tool is missing. Is this PiKVM OS?"
done
command -v kvmd-otgconf > /dev/null || fail "kvmd-otgconf not found. Is this PiKVM OS, and is it up to date?"
others="$(kvmd-otgconf -l | python3 ./kvmd-mtp-web --switches)" || fail "This PiKVM shows nothing on USB by itself, or it isn't up to date. The shared folder needs a V2, V3, V4, or a self-made one with type: otg, and pikvm-update"
id kvmd-nginx > /dev/null 2>&1 || fail "The user kvmd-nginx is missing. Is this PiKVM OS?"
nginx -V 2>&1 | grep -q -- --with-http_dav_module || fail "This nginx can't take uploads (no http_dav_module)"
modprobe usb_f_fs || fail "This kernel can't do it (no usb_f_fs module)"
[ -d /etc/kvmd/override.d ] || fail "/etc/kvmd/override.d is missing. Update PiKVM first: pikvm-update"

SWITCH=/etc/kvmd/override.d/mtp-switch.yaml
MSD=/var/lib/kvmd/msd
IMAGES=var-lib-kvmd-msd-memory.mount # systemd wants it called like the folder

# What PiKVM's own web server service does when it starts, but with a copy, so a mistake can't take the web interface down
nginx_works() {
	kvmd-nginx-mkconf /etc/kvmd/nginx/nginx.conf.mako /run/kvmd-mtp-nginx-test.conf &&
		nginx -e stderr -t -q -p /etc/kvmd/nginx -c /run/kvmd-mtp-nginx-test.conf -g 'pid /run/kvmd-mtp-nginx-test.pid; user kvmd-nginx; error_log stderr;'
	local rc=$?
	rm -f /run/kvmd-mtp-nginx-test.conf /run/kvmd-mtp-nginx-test.pid
	return "$rc"
}

# The memory of this PiKVM decides how big the folder may get. It is taken only while there are files in it.
size=256
total=$(($(sed -n 's/^MemTotal: *\([0-9]*\) kB$/\1/p' /proc/meminfo) / 1024))
[ "$size" -le $((total / 5)) ] || size=$((total / 5))
images=150 # The file exchange's stick has 128
[ "$images" -le $((total / 5)) ] || images=$((total / 5))

# Without this, a mistake that is there already would look like one of the shared folder
hint=""
[ ! -e /usr/local/bin/kvmd-mtp-uninstall ] || hint=". It may be the installed version of this add-on: run kvmd-mtp-uninstall, then this again"
nginx_works || fail "PiKVM's web server doesn't accept its present configuration. Nothing was changed$hint"
kvmd -m > /dev/null || fail "PiKVM doesn't accept its present configuration. Nothing was changed$hint"

# Whatever goes wrong from here on, PiKVM must end up working as before
finish() {
	local rc=$?
	trap - EXIT
	if [ "$rc" != 0 ]; then
		echo "Taking everything out again ..." >&2
		bash ./uninstall.sh >&2 || true
	fi
	ro || echo "PiKVM's card couldn't be made read-only again. It will be after a restart" >&2
	exit "$rc"
}
trap finish EXIT
rw

systemctl stop kvmd-mtp-guard.service kvmd-mtp-button.path kvmd-mtp.service 2> /dev/null || true
rm -rf /etc/kvmd-mtp/off # What the guard has moved aside comes anew

install -Dm755 "bin/umtprd-$arch" /usr/local/bin/umtprd
install -Dm755 kvmd-mtp-ctl /usr/local/bin/kvmd-mtp-ctl
install -Dm755 kvmd-mtp-web /usr/local/bin/kvmd-mtp-web
install -Dm755 kvmd-mtp-guard /usr/local/bin/kvmd-mtp-guard
install -Dm755 uninstall.sh /usr/local/bin/kvmd-mtp-uninstall
for unit in kvmd-mtp.service kvmd-mtp-web.service kvmd-mtp-guard.service kvmd-mtp-button.path kvmd-mtp-button.service; do
	install -Dm644 "$unit" "/etc/systemd/system/$unit"
done
install -Dm644 sysusers.conf /etc/sysusers.d/kvmd-mtp.conf
install -Dm644 tmpfiles.conf /etc/tmpfiles.d/kvmd-mtp.conf
install -Dm644 umtprd.conf /etc/kvmd-mtp/umtprd.conf
if [ ! -e /etc/kvmd-mtp/env ]; then
	install -Dm644 env /etc/kvmd-mtp/env
	sed -i "s/^SHARE_SIZE=.*/SHARE_SIZE=${size}M/" /etc/kvmd-mtp/env
fi
systemd-sysusers /etc/sysusers.d/kvmd-mtp.conf
systemd-tmpfiles --create /etc/tmpfiles.d/kvmd-mtp.conf

install -Dm644 extras/manifest.yaml /usr/share/kvmd/extras/mtp/manifest.yaml
install -Dm644 extras/nginx.ctx-server.conf /usr/share/kvmd/extras/mtp/nginx.ctx-server.conf
install -Dm644 -t /usr/share/kvmd/extras/mtp/page extras/page/*
nginx_works || fail "PiKVM's web server doesn't accept the shared folder"

# Switches for the app, for the folder and for whatever else is on the USB port, because there may not be room for everything at once.
# The first keyboard and mouse get none: with them off, nobody could turn them on again.
{
	echo "# Made by kvmd-mtp: lets the Pocket KVM app turn on and off what is on PiKVM's USB port"
	echo "kvmd:"
	echo "    gpio:"
	echo "        drivers:"
	echo "            otgconf:"
	echo "                type: otgconf"
	echo "        scheme:"
	for func in ffs.usb0 ${others//ffs.usb0/}; do
		echo "            $func:"
		echo "                driver: otgconf"
		echo "                pin: $func"
		echo "                mode: output"
		echo "                pulse: false"
	done
} > "$SWITCH"
kvmd -m > /dev/null || fail "PiKVM doesn't accept the switch"

# A place in memory for images, so that the file exchange doesn't wear the card. It isn't worth failing for.
make_images() {
	if grep -qE "^[^#]*[[:space:]]$MSD/memory/?[[:space:]]" /etc/fstab; then
		images_say="set up already in /etc/fstab"
	elif [ -e "/etc/systemd/system/$IMAGES" ]; then
		images_say="set up already"
		systemctl enable -q --now "$IMAGES" && mountpoint -q "$MSD/memory"
	elif ! mountpoint -q "$MSD"; then
		images_say="left out, this PiKVM has no storage for images"
	elif [ -n "$(find "$MSD/memory" -mindepth 1 -print -quit 2> /dev/null)" ]; then
		images_say="left out, there are files in $MSD/memory already"
	else
		images_say="on"
		make_images_folder &&
			sed "s/@SIZE@/$images/" images-in-memory.mount > "/etc/systemd/system/$IMAGES" &&
			systemctl daemon-reload && systemctl enable -q --now "$IMAGES" && mountpoint -q "$MSD/memory"
	fi
}
make_images_folder() {
	[ ! -d "$MSD/memory" ] || return 0
	local rc=0 was
	was="$(findmnt -n -o OPTIONS "$MSD")"
	kvmd-helper-otgmsd-remount rw > /dev/null 2>&1 && mkdir "$MSD/memory" || rc=1
	[[ "$was" == rw* ]] || kvmd-helper-otgmsd-remount ro > /dev/null 2>&1 || true # kvmd does it as well after the next upload
	return "$rc"
}

systemctl daemon-reload
make_images || images_say="couldn't be set up. Everything else works"
systemctl enable kvmd-mtp.service kvmd-mtp-web.service kvmd-mtp-guard.service kvmd-mtp-button.path # Not the button itself, see there
systemctl start kvmd-mtp.service || fail "The shared folder didn't start, see: journalctl -u kvmd-mtp -b"
systemctl restart kvmd-mtp-web.service kvmd-mtp-button.path kvmd.service kvmd-nginx.service
systemctl start kvmd-mtp-guard.service

echo
kvmd-otgconf -l
echo
echo "Done. To remove it: kvmd-mtp-uninstall"
echo "Images in memory for the file exchange: $images_say"
echo "In Pocket KVM turn on \"Shared folder\" in the app settings, then start it from the menu."
