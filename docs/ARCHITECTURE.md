# Architecture

Three modules, all Kotlin, and an optional add-on for PiKVM itself in `pikvm`:

- **`core`** is PiKVM's protocol, input handling, state and macros. It knows neither Android nor Windows, is used by both apps, and is tested on any computer, also against PiKVM's real server.
- **`android`** is the Android app: screens (Jetpack Compose), video, sound, camera, storage, the service.
- **`desktop`** is the app for Windows and Linux: the window (Compose for Desktop), video, sound, camera, storage, the tray, and what only Windows allows, such as taking the keyboard.

A fix in the protocol belongs in `core`. The two apps' screens look alike and share many names, but are separate code: one is
for fingers and Android's life cycle, the other for a mouse and several windows.

## Core

| Where | What |
|---|---|
| `core/KvmClient` | Every HTTP call, login, cookies, certificate pinning (`Tls`) |
| `core/KvmSession` | The WebSocket: binary input, state events, pings, reconnecting |
| `core/StateReducer` | PiKVM sends partial updates; this merges them into one `KvmState` |
| `core/HidInput` | One place through which all input goes: sticky keys, shortcut key, pacing of moves, releasing everything on disconnect |
| `core/TouchEngine`, `Viewport` | Gestures and zoom, without Android, so the timing can be tested |
| `core/Janus` | Signalling for PiKVM's WebRTC plugin |
| `core/Macro` | Scripts in the web interface's format |
| `core/VideoSockets` | The other two video streams |
| `core/FatImage` | Makes a USB stick image out of files, while it is being uploaded |
| `core/FatStick` | Reads such an image after another computer wrote to it. Trusts nothing in it |
| `core/SharedFolder` | The folder that both computers see at once, and what fits on PiKVM's USB port. Its other half is in [`pikvm/kvmd-mtp`](../pikvm/kvmd-mtp/README.md) |

- **Janus trickles.** PiKVM's addresses arrive after the offer, or before we have processed it, so early ones wait in a queue.
- **A new offer for every change.** Turning the microphone on, or the computer opening the webcam, means reconnecting the media. The web interface does the same. Muting on a PC only silences the track.
- **Stereo** needs `stereo=1` added to our answer.
- **The camera must match exactly.** PiKVM throws away frames that aren't the size the computer asked for, and it reads that size from the stream, which works only with H.264's Baseline profile. Both apps crop and scale every frame themselves, and keep WebRTC's own scaling out.
- **Closing sends what is waiting first**, such as the release of held keys. Only broken connections are cut off.
- `KeyTable.kt` is generated from kvmd's `keymap.csv`.

## Android

```
 fingers ──▶ ScreenArea ─ TouchEngine ─┐                               
 keyboard ─▶ ImeView ─ ImeBuffer ──────┼▶ HidInput ─▶ KvmSession ══ wss /api/ws ══▶ PiKVM
 panels ───▶ Kvm (interface) ──────────┴▶ KvmClient ═══ https /api/... ═════════▶
                                          KvmState ◀─ StateReducer ◀─ events ◀══
 screen ◀── WebRtcPlayer ◀═ janus/ws + RTP ═▶ │ DirectPlayer ◀═ /api/media/ws │ Mjpeg ◀═ /streamer/stream
```

| Where | What |
|---|---|
| `session/ActiveSession` | One connection, implementing the `Kvm` interface that the screens see |
| `session/SessionService` | Keeps the microphone, camera and transfers going in the background |
| `session/AppLock` | When the fingerprint lock closes |
| `media` | The three players, camera frames, audio routes |
| `ui` | Screens and panels. They know only `Kvm`, so tests and screenshots use a fake one |

- **H.264 Baseline only.** The WebRTC library leaves the profile to the phone, so `H264EncoderFactory` sets it. It also uses Android's software encoder when there is no hardware one; without any encoder WebRTC drops the whole connection.
- **Everything about a WebRTC connection runs on one thread.** Its objects point to native memory, and touching one after it is freed crashes the app.
- **Whoever makes a frame frees it.** `ExactSizeProcessor` makes up to two new ones from every camera picture. `CameraFramesTest` counts that all of them are given back.
- **Late timers.** When the phone is busy, a finger may already have lifted when the hold timer fires. `ScreenArea` checks for waiting events first, otherwise clicks turn into right clicks.
- **`org.jni_zero` must survive shrinking** or the release build crashes as WebRTC loads. `scripts/check-apk.sh` checks that.

## Desktop

Runs on Java 21, which the program brings along.

```
 keyboard ─▶ KeyboardHook ─▶ KeyGate ─┐
 mouse ────▶ ScreenArea ──────────────┼▶ HidInput ─▶ KvmSession ══ wss /api/ws ══▶ PiKVM
 panels ───▶ Kvm (interface) ─────────┴▶ KvmClient ═══ https /api/... ═════════▶
                                         KvmState ◀─ StateReducer ◀─ events ◀══
 window ◀── VideoScreen ◀─ WebRtcPlayer ◀═ janus/ws + RTP ═▶ │ PicturePlayer ◀═ /api/media/ws or /streamer/stream
```

| Where | What |
|---|---|
| `Main` | The windows, the tray, notifications |
| `App` | What outlives the window: stores, the connection, keyboard and mouse capture |
| `session/ActiveSession` | One connection, implementing the `Kvm` interface that the screens see |
| `session/Shared` | Copying whole folders into the shared folder and out of it |
| `session/Sticks`, `Exchange` | Which image on PiKVM is the USB stick made of files, and whose turn it is in the file exchange |
| `media/WebRtcPlayer` | Video, sound, microphone and camera over WebRTC |
| `media/PicturePlayer` | Direct H.264 (decoded by FFmpeg) and MJPEG |
| `media/VideoScreen` | Holds the newest frame and draws it in any window |
| `media/Hardware`, `Webcam` | Which devices there are; the camera's frames |
| `system/KeyGate` | Decides which computer gets a key. Knows nothing of Windows, so it is tested without it |
| `system/KeyboardHook`, `RawMouse`, `HeldPointer`, `Desktop` | The calls to Windows. On Linux, keys come from the window, and movement from the pointer |
| `ui` | Screens and panels. They know only `Kvm`, so tests and screenshots use a fake one |

- **Alt Tab in a window** is awkward, because Alt has already gone to the other computer, and been hidden from Windows, when Tab arrives. `KeyGate` releases it over there and presses it here, marked so the hook lets it pass.
- **AltGr** arrives from Windows as Ctrl plus AltGr. The Ctrl is invented and gets dropped.
- **What the WebRTC library hands out has to be given back.** Every video frame must be released, or memory grows by 40 MB a second at 720p. Tracks can't be freed while a sender or transceiver object is still held. Clean-up runs on one thread, step by step, and the video loop survives errors as well as exceptions.
- **A grabbed mouse** is read directly from the device, so that nothing gets lost and Windows adds no acceleration of its own. The hidden pointer stays on one spot. Where that isn't possible, `HeldPointer` puts it back after each movement, which is why that spot keeps away from the edges. Under Wayland not even that works, so the app says so and leaves the mouse alone.
- **PiKVM notices changes in its image storage a second late.** Until then a new image can't be read or deleted, and the name of a deleted one is still taken. `ActiveSession` waits for the list instead of for a fixed time.
- **A computer looks at the kind of drive only when USB is connected.** So after a change between CD and stick, `KvmClient.plugDriveIn` takes PiKVM's USB cable out for a moment. What the computer saw last is forgotten with every new connection to PiKVM, which may have restarted, and when another app plugs in the other kind.
- **Never too much on the USB port.** PiKVM's switches don't count, and when the kernel refuses, the whole port is off, keyboard included. So the app counts first, and if it is refused all the same, it takes the new device out again. `core/UsbControl` does both for both apps.
- **One switch, one place.** What has a menu of its own is turned on and off only there. Other menus say what is missing and lead to it.
- **No model is built in.** What a PiKVM can do and how much room it has comes from its own answers, so there are no lists of models to keep up to date. `testing/run-models.sh` checks that with one of each kind.
- **Whose turn it is in the file exchange** comes from PiKVM's state, not from what the app did last, because the drive can be changed in other places too.
- **What Windows calls must stay alive.** Java may clear away a callback that nothing in Java uses any more. `KeyboardHook` holds on to its own until the hook is gone.
- **WebRTC picks sound devices by itself** while it starts, so ours are set after that.
- **Machine code lies next to the program** in `native`, not inside jars, so nothing is unpacked into temporary folders at start. The paths are Java options in `desktop/build.gradle.kts`.
- **Two halves of Compose use the same file names.** The build renames one of them, because jpackage wants everything in one folder.
