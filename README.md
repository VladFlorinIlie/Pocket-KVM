# Pocket KVM

[![Tests](https://github.com/VladFlorinIlie/Pocket-KVM/actions/workflows/tests.yml/badge.svg)](https://github.com/VladFlorinIlie/Pocket-KVM/actions/workflows/tests.yml)
[![License: GPL v3](https://img.shields.io/badge/license-GPLv3-blue.svg)](LICENSE)

Open source apps for controlling a computer through [PiKVM](https://pikvm.org), for Android, Windows and Linux. They do what
PiKVM's web interface does: on a phone or tablet built for fingers, on a PC in a real window that gets every key.

They talk only to your PiKVM. No account, no cloud, no ads, no analytics. Nothing has to be installed or changed on PiKVM: install the app and log in.

<p>
  <img src="docs/images/android-touchpad.png" width="24%" alt="Touchpad under the remote screen">
  <img src="docs/images/android-typing.png" width="24%" alt="Typing with the phone's keyboard">
  <img src="docs/images/android-sound.png" width="24%" alt="Sound, microphone and camera">
  <img src="docs/images/android-drive.png" width="24%" alt="Virtual drive">
</p>
<p><img src="docs/images/android-landscape.png" width="97%" alt="See-through keyboard over the picture in landscape"></p>
<p><img src="docs/images/windows.png" width="97%" alt="On Windows, with the menu open"></p>

## What they do

- **Screen**: WebRTC, direct H.264 or MJPEG. Zoom, rotate, screenshots.
- **Keyboard and mouse**: everything the web interface has, and an on-screen PC keyboard that can float over the picture or be see-through.
- **Sound, microphone, webcam**: hear the computer, and give it your microphone and camera over USB, for video meetings for example.
- **Text**: paste into the computer, and copy text off its screen (OCR).
- **Power**: ATX buttons and lights, Wake-on-LAN, GPIO.
- **Virtual drive**: upload, download, mount from the network, CD or USB stick.
- **Shared folder** (beta, Windows and Linux): one folder that both computers use at the same time. **USB port** shows what PiKVM has plugged in and the room for more. Only these two need a small [add-on on PiKVM](pikvm/kvmd-mtp/README.md). It is optional: without it they aren't available, and everything else works the same.
- **PiKVM Switch**: ports, EDIDs, colours.
- **Also**: bigger or smaller buttons and text, shortcuts, macros that work in the web interface too, terminal, live log, health warnings.

| Only on Android | Only on a PC |
|---|---|
| A touchpad with real buttons, or tap right on the picture | The Windows key and Alt Tab reach the other computer (Windows) |
| Your phone's keyboard, plus the keys it lacks | Stays in the tray with the window closed |
| Floating window over other apps | Small window on top of others |
| Fingerprint lock | Mute shortcut that works in every program (Windows) |
| | Drop files on the window and they arrive as a USB stick |
| | A folder that both computers use in turns |

The full list, next to the web interface, is in [docs/FEATURES.md](docs/FEATURES.md).

## Install

You need a PiKVM, as it is. Only microphone and camera need it to be set up for [audio](https://docs.pikvm.org/audio/) and
[camera](https://docs.pikvm.org/camera/). Everything is under [Releases](../../releases).

**Android 10 or newer:** download the `.apk`, open it on your device and allow the installation. Phones and tablets need
`arm64-v8a`; `x86_64` is for emulators and some Chromebooks.

**Windows 10 or 11, 64-bit:** the `.msi` installs the app for your account, the `portable.zip` runs from any folder. Windows may
say it protected your PC, because the program isn't signed with a paid certificate: **More info › Run anyway**.

**Linux, 64-bit, from about 2022 on:** the `.deb` is for Debian, Ubuntu and their relatives. On anything else unpack the
`linux-x64.tar.gz` anywhere and start `PocketKVM/bin/PocketKVM`.

Then add your PiKVM's address and login, and connect. The first time, the app shows the certificate's fingerprint. To check
it, run this on the PiKVM:

```sh
openssl x509 -in /etc/kvmd/nginx/ssl/server.crt -noout -fingerprint -sha256
```

How to use everything: guide for [Android](docs/GUIDE-ANDROID.md), guide for [Windows and Linux](docs/GUIDE-DESKTOP.md).

## Away from home

Don't expose PiKVM to the internet. Use a VPN such as [Tailscale](https://docs.pikvm.org/tailscale/) or WireGuard. If the
picture won't start over WebRTC, switch the video mode to **Direct H.264**, which needs nothing but the normal HTTPS
connection. Sound, microphone and camera work only over WebRTC.

## Trust

Passwords are encrypted, and certificates are pinned. What is protected and what isn't:
[docs/SECURITY.md](docs/SECURITY.md).

## Build it yourself

```sh
./gradlew :android:assembleRelease     # needs JDK 21 and the Android SDK
./gradlew :desktop:program             # needs JDK 21; for the system it runs on
```

Signing and releases are explained in [docs/BUILDING.md](docs/BUILDING.md), the code's layout in
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), and testing against PiKVM's real server code, without a PiKVM, in
[docs/TESTING.md](docs/TESTING.md).

## Contributing

Bug reports and pull requests are welcome, see [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[GPL-3.0](LICENSE). Libraries and their licenses are listed in [docs/THIRD-PARTY.md](docs/THIRD-PARTY.md).

An independent project, not made or endorsed by the PiKVM project.
