# Security

## What both apps do

- **Only your PiKVM.** The apps connect to the addresses you add. The one exception is the STUN server that *your PiKVM* tells it to use for WebRTC, Google's by default; it learns your IP address. Change it on PiKVM, or use Direct H.264, which has none. There is no check for updates.
- **HTTPS by default.** Plain HTTP only if you type `http://`, and the app warns you.
- **Certificates.** One signed by a known authority is accepted. For any other, you see its SHA-256 fingerprint, and the app then accepts only that one for this PiKVM. A change stops the connection before your password is sent.
- **Microphone and camera** turn on only when you ask for it, and you can see that they are on: a notification on Android, a red dot in the tray on a PC.

- **The add-on for the shared folder** treats the computer behind PiKVM as a stranger. What it does about that is on [its own page](../pikvm/kvmd-mtp/README.md#how-it-works).

## On Android

- **Passwords** and PiKVM's login token are encrypted with AES-GCM. The key is in Android's keystore and can't leave the device.
- **No backup** of the app's data to the cloud or to another phone.
- **Typing** goes through a field that tells keyboards not to learn or suggest. A keyboard app can still see what you type, as anywhere on Android.
- **Permissions:** network, microphone, camera, Bluetooth headsets, notifications, vibration, fingerprint, and running in the background while the microphone or camera is on or a file is copied. No storage, location or contacts.

### The fingerprint lock

It stops somebody who has your unlocked phone from opening the app. It is a lock on the app's door: your saved passwords are
protected by the keystore, not by the fingerprint, so it doesn't help against someone with root access. If you remove the
screen lock from your phone, Android has nothing left to check, and you'll need to set one up again to get in.

## On Windows

- **Passwords** and PiKVM's login token are encrypted by Windows (DPAPI). Only your Windows account on this computer can read them.
- **No administrator rights.** The installer puts the app into your own account.

### The keyboard

To pass on the Windows key or Alt Tab, the app has to see keys before Windows acts on them. It uses a keyboard hook for that, as
remote desktop programs do. The hook exists only while the app's window is in front, connected, and you aren't typing into one of its
own fields; it is removed as soon as you switch to another program. Keys go to your PiKVM and nowhere else, and are not stored,
unless you record a macro. The code is in [`KeyboardHook.kt`](../desktop/src/main/kotlin/dev/pocketkvm/system/KeyboardHook.kt) and
[`KeyGate.kt`](../desktop/src/main/kotlin/dev/pocketkvm/system/KeyGate.kt).

### No lock of its own

Any program running under your Windows account can ask Windows to decrypt what the app has stored. Lock your computer when you
leave it.

## On Linux

- **Passwords** and PiKVM's login token are encrypted with a key in a file that only your account can read. That keeps them out of backups and screenshots of the settings, not from programs running under your account.
- **Keys** are taken only from the app's own window. There is no hook.

## What they can't do

Whoever has your PiKVM login controls the computer. Use a strong password, turn on
[two-factor login](https://docs.pikvm.org/auth/), and reach PiKVM through a VPN and not through an open port.

## Checking a download

Every release has a `SHA256SUMS` file. GitHub builds the files from the tagged source; the runs are under **Actions**.

- **Android:** `apksigner verify --print-certs PocketKVM-*.apk` shows who signed it; it must be the same for every release. Android refuses updates signed by anyone else.
- **Windows and Linux:** the files aren't signed, so compare the checksum: `Get-FileHash .\PocketKVM-*.zip` in PowerShell, `sha256sum -c SHA256SUMS --ignore-missing` on Linux.

## Reporting a problem

Use **Security › Report a vulnerability** on GitHub rather than an issue. If that isn't available, open an issue that says
only that you'd like to report something privately.
