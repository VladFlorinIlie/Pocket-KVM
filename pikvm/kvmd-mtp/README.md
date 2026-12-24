# kvmd-mtp: the add-on for PiKVM

**You don't need this to use Pocket KVM.** The apps work with PiKVM as it is; without the add-on only the features below aren't available, or have to be set up by hand. It can be removed at any time with
`kvmd-mtp-uninstall`.

The add-on, in beta, prepares PiKVM for three things that it can't do by itself:

- **[Shared folder](../../docs/GUIDE-DESKTOP.md#shared-folder)** (desktop app): the computer behind PiKVM sees a phone-like device (MTP) with a folder in it. Both sides can use it at the
  same time, and nothing has to be installed on that computer.
- **[USB port](../../docs/GUIDE-DESKTOP.md#usb-port)** (both apps): what PiKVM has plugged in, the room for more, and a switch for each. The virtual drive can be stopped and started, too.
- **[Images in PiKVM's memory](../../docs/GUIDE-DESKTOP.md#keeping-the-exchange-in-pikvms-memory)** (both apps): the file exchange and small images don't wear the SD card.

It works on a PiKVM V2, V3 or V4, or a self-made one with USB emulation (`type: otg`), and needs a current PiKVM OS. A V0 or V1 has no USB port of its own for the
computer. The installer notices that and changes nothing.

## Installing

Take `kvmd-mtp.tar.gz` from the [releases](https://github.com/VladFlorinIlie/Pocket-KVM/releases), copy it to PiKVM, and unpack and install it there as root:

```
scp kvmd-mtp.tar.gz root@pikvm:/tmp/
ssh root@pikvm
cd /tmp
tar xzf kvmd-mtp.tar.gz
bash kvmd-mtp/install.sh
```

Every step is checked, and if one fails, everything is taken out again. PiKVM's web interface is away for some seconds. Installing it again updates it.
`kvmd-mtp-uninstall` removes it.

**Run it again after you changed what PiKVM has on USB**, such as a microphone, a camera or a network card. It makes a switch for each, so that the app can turn it off.
`/tmp` is empty after a restart, so copy and unpack the archive again for that.

**After an update of PiKVM** there is nothing to do. Should PiKVM's server or web server not keep running with the add-on, the add-on takes itself out within some minutes
and PiKVM works as if it weren't there. The app then says that the add-on is missing. Take its latest version and install it again. `journalctl -u kvmd-mtp-guard` shows
whether that has happened.

## What it changes on PiKVM

It only adds files. None of PiKVM's own files is changed, and nothing in your `override.yaml`. `kvmd-mtp-uninstall` removes everything in this list.

| Added | What for |
|---|---|
| `/usr/local/bin/umtprd` | The program that talks MTP with the computer |
| `/usr/local/bin/kvmd-mtp-ctl`, `kvmd-mtp-web`, `kvmd-mtp-guard`, `kvmd-mtp-uninstall` | Starting and stopping, answers for the app, looking after PiKVM, removing |
| `/etc/systemd/system/kvmd-mtp.service`, `kvmd-mtp-web.service` | The folder and the answers for the app, started with PiKVM |
| `/etc/systemd/system/kvmd-mtp-guard.service` | Looks once after each start whether PiKVM keeps running with the add-on, and takes it out if not |
| `/etc/systemd/system/kvmd-mtp-button.path`, `kvmd-mtp-button.service` | Run while you share, so that PiKVM's start page has the button only then |
| `/etc/kvmd-mtp/` | The [settings](#settings) |
| `/etc/kvmd/override.d/mtp-switch.yaml` | Switches for the folder and for everything else on the USB port but the keyboard and the first mouse. These are [PiKVM's own](https://docs.pikvm.org/usb_dynamic), the same as from `kvmd-otgconf --make-gpio-config` |
| `/usr/share/kvmd/extras/mtp/` | Addresses in PiKVM's web server, behind PiKVM's login, and the [page for a browser](#in-a-browser) |
| `/etc/systemd/system/var-lib-kvmd-msd-memory.mount`, and the folder `/var/lib/kvmd/msd/memory` for it | The images in memory. Left out if PiKVM has no storage for images, or if you have set this up yourself |
| `/etc/sysusers.d/kvmd-mtp.conf`, `/etc/tmpfiles.d/kvmd-mtp.conf` | The user `kvmd-mtp`, which has no rights, and its folders in memory. PiKVM's web server becomes a member of its group |

While it runs, there are also `/run/kvmd-mtp` with the files (in memory), `/dev/ffs-mtp`, and one more function, `ffs.usb0`, in PiKVM's USB gadget. That one isn't
plugged in until you start sharing.

The installer makes PiKVM's card writable for these files and read-only again afterwards. At the end it restarts `kvmd` and `kvmd-nginx`. Keyboard, mouse and virtual drive
stay as they are. PiKVM doesn't have to restart.

## The room on the USB port

PiKVM can show the computer only so much at once. `kvmd-otgconf -l` lists it, and [the guide](../../docs/GUIDE-DESKTOP.md#usb-port) has a table. The folder needs 3 of usually 9 slots, which
PiKVM calls endpoints. The app counts before it plugs something in, because PiKVM's own switches don't: with too much on it the whole port fails, keyboard included.

## Settings

In `/etc/kvmd-mtp/env`: the size of the folder, and whether it is plugged in whenever PiKVM starts. The folder is in PiKVM's memory, so it doesn't wear the
SD card and is empty after a restart. It takes up only as much memory as there is in it, at most 256 MB or a fifth of PiKVM's memory. What the computer calls the device is in `/etc/kvmd-mtp/umtprd.conf`; installing again puts that back.

The images in memory have a limit of their own, 150 MB or a fifth of the memory. That is enough for the exchange's usual stick of 128 MB. For another size, change `size=` in
`/etc/systemd/system/var-lib-kvmd-msd-memory.mount` and restart PiKVM. Installing again keeps it.

On PiKVM itself, `kvmd-mtp-ctl on` and `off` start and stop sharing, and `journalctl -u kvmd-mtp` shows what happened. The files are in `/run/kvmd-mtp/share`.

## In a browser

While you share, PiKVM's start page has **Shared folder**: a plain page to list, upload, download and delete files, for a phone or a computer without the app. Starting and
stopping is up to the app.

## How it works

| Part | What it does |
|---|---|
| `kvmd-mtp-ctl run` | Adds one more function to PiKVM's USB gadget, starts the MTP program, and tidies up after it. If that program crashes, keyboard and mouse stay |
| `umtprd` | [uMTP-Responder](https://github.com/viveris/uMTP-Responder), which talks to the computer, with [our fixes](umtprd/fixes.patch) |
| `extras/nginx.ctx-server.conf` | Uploads, downloads and deleting for the app, through PiKVM's own web server and behind its login |
| `extras/page` | The page for a browser. It uses the same addresses as the app |
| `kvmd-mtp-web` | Tells the app what is in the folder and on the USB port. It can only read |
| `kvmd-mtp-guard` | If PiKVM's server or web server doesn't run for 40 seconds without a break, it moves the switches and the web server's part to `/etc/kvmd-mtp/off` and starts both again. If that didn't help, something else is wrong, and it puts everything back |

It uses what PiKVM offers for this, so that an update has little to break:

| From PiKVM | What for | If it changes |
|---|---|---|
| Its API, with the [`otgconf` switches](https://docs.pikvm.org/usb_dynamic) | Plugging in and out | Sharing doesn't start |
| `kvmd-otgconf` | What is on the USB port and the room there | The add-on doesn't start, and says so |
| `override.d` and `extras`, its folders for additions | The switches, the web addresses and the button | The guard takes the add-on out |
| Its login check, `/auth/check` | Nobody gets at the files without PiKVM's login | The folder refuses everybody |
| The name of its USB gadget, `kvmd`, and its list of functions in `/run/kvmd/otg` | Adding the folder. PiKVM has no command for a device it doesn't know | The add-on doesn't start, or the folder can't be plugged in |

The computer behind PiKVM may not be trustworthy, so:

- `umtprd` runs as a user of its own, without any rights and without network. It has only the folder and its own USB function.
- Files are only ever downloaded. PiKVM's address never shows one as a page, which could otherwise act with your login.
- The app replaces names that could lead out of the folder you save to.

`umtprd/build.sh` builds the archive. `umtprd/fuzz.sh` sends the MTP program random messages, and reports every error in how it uses memory. Run it after a
change to the patch or to the version in `build.sh`.
