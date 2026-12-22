# Security

## What the app does

- **Only your PiKVM.** The app connects to the addresses you add. The one exception is the STUN server that *your PiKVM* tells it to use for WebRTC, Google's by default; it learns your IP address. Change it on PiKVM, or use Direct H.264, which has none.
- **HTTPS by default.** Plain HTTP only if you type `http://`, and the app warns you.
- **Certificates.** One that Android trusts is accepted. For any other, you see its SHA-256 fingerprint, and the app then accepts only that one for this device. A change stops the connection before your password is sent.
- **Passwords** and PiKVM's login token are encrypted with AES-GCM. The key is in Android's keystore and can't leave the device.
- **No backup** of the app's data to the cloud or to another phone.
- **Microphone and camera** turn on only when you tap. A notification stays while they run.
- **Typing** goes through a field that tells keyboards not to learn or suggest. A keyboard app can still see what you type, as anywhere on Android.
- **Permissions:** network, microphone, camera, Bluetooth headsets, notifications, vibration, fingerprint, and running in the background while the microphone or camera is on or a file is copied. No storage, location or contacts.

## The fingerprint lock

It stops somebody who has your unlocked phone from opening the app. It is a lock on the app's door: your saved passwords are
protected by the keystore, not by the fingerprint, so it doesn't help against someone with root access. If you remove the
screen lock from your phone, Android has nothing left to check, and you'll need to set one up again to get in.

## What it can't do

Whoever has your PiKVM login controls the computer. Use a strong password, turn on
[two-factor login](https://docs.pikvm.org/auth/), and reach PiKVM through a VPN and not through an open port.

## Checking a download

Every release has a `SHA256SUMS` file. `apksigner verify --print-certs PocketKVM-*.apk` shows who signed it; it must be the
same for every release. Android refuses updates signed by anyone else.

## Reporting a problem

Use **Security › Report a vulnerability** on GitHub rather than an issue. If that isn't available, open an issue that says
only that you'd like to report something privately.
