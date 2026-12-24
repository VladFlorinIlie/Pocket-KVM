#!/bin/bash
# Takes everything off a PiKVM that install.sh has put there. Run as root. The files in the folder are gone afterwards.
set -uo pipefail # Not -e: whatever fails, the rest has to go as well

if [ "$(id -u)" != 0 ]; then
	echo "Run this as root" >&2
	exit 1
fi

failed=""
in_use=""
rw
trap 'ro || echo "The card couldn'"'"'t be made read-only again. It will be after a restart" >&2' EXIT

# What the app turned off, since its switches go away here. All but the drive, which some people have off by themselves
off=""
while read -r func; do
	case "$func" in ffs.* | mass_storage.*) continue ;; esac
	[ -L "/sys/kernel/config/usb_gadget/kvmd/configs/c.1/$func" ] || off="$off $func"
done < <(sed -n 's/^ *pin: \([a-z0-9_.]*\)$/\1/p' /etc/kvmd/override.d/mtp-switch.yaml 2> /dev/null)

systemctl disable --now kvmd-mtp-guard.service kvmd-mtp-button.path kvmd-mtp-web.service kvmd-mtp.service 2> /dev/null || true
systemctl stop kvmd-mtp-button.service 2> /dev/null || true
rm -f /etc/systemd/system/kvmd-mtp{,-web,-guard,-button}.service /etc/systemd/system/kvmd-mtp-button.path /etc/tmpfiles.d/kvmd-mtp.conf /etc/sysusers.d/kvmd-mtp.conf /etc/kvmd/override.d/mtp-switch.yaml
rm -rf /usr/share/kvmd/extras/mtp /etc/kvmd-mtp/off
rm -f /etc/kvmd-mtp/umtprd.conf /etc/kvmd-mtp/env
rm -f /usr/local/bin/umtprd /usr/local/bin/kvmd-mtp-ctl /usr/local/bin/kvmd-mtp-web /usr/local/bin/kvmd-mtp-guard /usr/local/bin/kvmd-mtp-uninstall
# Only what the installer has made. Someone may have done the same in /etc/fstab
IMAGES=var-lib-kvmd-msd-memory.mount
if [ -e "/etc/systemd/system/$IMAGES" ]; then
	systemctl disable -q --now "$IMAGES"
	rm -f "/etc/systemd/system/$IMAGES"
	# systemd doesn't say when it couldn't
	if mountpoint -q /var/lib/kvmd/msd/memory; then
		in_use="The images in memory are in use. They stay until PiKVM restarts"
	elif kvmd-helper-otgmsd-remount rw > /dev/null 2>&1; then
		rmdir /var/lib/kvmd/msd/memory 2> /dev/null || true
		kvmd-helper-otgmsd-remount ro > /dev/null 2>&1 || true
	fi
fi
rmdir /etc/kvmd-mtp 2> /dev/null || true
systemctl daemon-reload
for func in $off; do
	kvmd-otgconf --enable-function "$func" > /dev/null || echo "$func stays off until PiKVM starts again" >&2
done
systemctl restart kvmd-nginx.service kvmd.service || failed=1
if mountpoint -q /run/kvmd-mtp; then
	umount /run/kvmd-mtp || umount -l /run/kvmd-mtp
fi
rmdir /run/kvmd-mtp/share /run/kvmd-mtp/tmp /run/kvmd-mtp /dev/ffs-mtp 2> /dev/null || true
if id kvmd-mtp > /dev/null 2>&1; then
	gpasswd -d kvmd-nginx kvmd-mtp > /dev/null || true
	userdel kvmd-mtp || true
fi
if [ -n "$failed" ]; then
	echo "Removed, but PiKVM's services didn't start again, see: systemctl --failed" >&2
	exit 1
fi
echo "Removed. ${in_use:-PiKVM is as before.}"
