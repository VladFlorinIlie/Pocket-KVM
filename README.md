# Pocket KVM

[![Tests](https://github.com/VladFlorinIlie/Pocket-KVM/actions/workflows/tests.yml/badge.svg)](https://github.com/VladFlorinIlie/Pocket-KVM/actions/workflows/tests.yml)
[![License: GPL v3](https://img.shields.io/badge/license-GPLv3-blue.svg)](LICENSE)

An open source Android app for controlling a computer through [PiKVM](https://pikvm.org). It does what PiKVM's web
interface does, built for fingers, phones and tablets.

It talks only to your PiKVM. No account, no cloud, no ads, no analytics.

<p>
  <img src="app/screenshots/phone.png" width="24%" alt="Touchpad under the remote screen">
  <img src="app/screenshots/phone-typing.png" width="24%" alt="Typing with the phone's keyboard">
  <img src="app/screenshots/phone-call.png" width="24%" alt="Sound, microphone and camera">
  <img src="app/screenshots/phone-drive.png" width="24%" alt="Virtual drive">
</p>
<p><img src="app/screenshots/wide-see-through.png" width="97%" alt="See-through keyboard over the picture in landscape"></p>
<p><img src="app/screenshots/tablet.png" width="97%" alt="On a tablet"></p>

## What it does

- **Screen**: WebRTC, direct H.264 or MJPEG. Pinch to zoom, rotate, screenshot, floating window.
- **Mouse and keyboard**: a touchpad with real buttons, or tap right on the picture. Your phone's keyboard plus the keys it lacks, a full PC keyboard, see-through or floating over the picture in landscape, and hardware mice and keyboards.
- **Sound, microphone, webcam**: hear the computer, and use your phone as its USB microphone and webcam, for video meetings for example.
- **Text**: paste into the computer, and copy text off its screen (OCR).
- **Power**: ATX buttons and lights, Wake-on-LAN, GPIO.
- **Virtual drive**: upload, download, mount from the network, CD or USB stick.
- **PiKVM Switch**: ports, EDIDs, colours.
- **Also**: shortcuts, macros that work in the web interface too, terminal, live log, health warnings, fingerprint lock.

The full list, next to the web interface, is in [docs/FEATURES.md](docs/FEATURES.md).

## Install

You need Android 10 or newer and a PiKVM. Microphone and camera need a PiKVM set up for
[audio](https://docs.pikvm.org/audio/) and [camera](https://docs.pikvm.org/camera/).

1. Download the APK from [Releases](../../releases). Phones and tablets need `arm64-v8a`; `x86_64` is for emulators and some Chromebooks.
2. Open it on your device and allow the installation.
3. Tap **Add**, enter your PiKVM's address and login, and connect.

The first time, the app shows the certificate's fingerprint. To check it, run this on the PiKVM:

```sh
openssl x509 -in /etc/kvmd/nginx/ssl/server.crt -noout -fingerprint -sha256
```

How to use everything is in the [guide](docs/GUIDE.md).

## Away from home

Don't expose PiKVM to the internet. Use a VPN such as [Tailscale](https://docs.pikvm.org/tailscale/) or WireGuard on
both ends and add the PiKVM by its VPN address. If the picture won't start over WebRTC, switch the video mode to
**Direct H.264**, which needs nothing but the normal HTTPS connection. Sound, microphone and camera work only over WebRTC.

## Trust

Passwords are encrypted with a key in Android's keystore, certificates are pinned, and nothing is backed up to the cloud.
What is protected and what isn't: [docs/SECURITY.md](docs/SECURITY.md).

## Build it yourself

```sh
./gradlew :app:assembleRelease
```

You need JDK 21 and the Android SDK. Signing and releases are explained in [docs/BUILDING.md](docs/BUILDING.md), the
code's layout in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), and testing against PiKVM's real server code, without a
PiKVM, in [docs/TESTING.md](docs/TESTING.md).

## Contributing

Bug reports and pull requests are welcome, see [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[GPL-3.0](LICENSE). Libraries and their licenses are listed in [docs/THIRD-PARTY.md](docs/THIRD-PARTY.md).

An independent project, not made or endorsed by the PiKVM project.
