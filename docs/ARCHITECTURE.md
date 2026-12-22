# Architecture

Two modules:

- **`core`** is plain Kotlin without Android: PiKVM's protocol, input handling, state, macros. It is tested on any computer, also against PiKVM's real server.
- **`app`** is everything Android: screens (Jetpack Compose), video, sound, camera, storage, the service.

```
            ┌────────────────────────── app ──────────────────────────┐
 fingers ──▶ ScreenArea ─ TouchEngine ─┐                               
 keyboard ─▶ ImeView ─ ImeBuffer ──────┼▶ HidInput ─▶ KvmSession ══ wss /api/ws ══▶ PiKVM
 panels ───▶ Kvm (interface) ──────────┴▶ KvmClient ═══ https /api/... ═════════▶
                                          KvmState ◀─ StateReducer ◀─ events ◀══
 screen ◀── WebRtcPlayer ◀═ janus/ws + RTP ═▶ │ DirectPlayer ◀═ /api/media/ws │ Mjpeg ◀═ /streamer/stream
```

| Where | What |
|---|---|
| `core/KvmClient` | Every HTTP call, login, cookies, certificate pinning (`Tls`) |
| `core/KvmSession` | The WebSocket: binary input, state events, pings, reconnecting |
| `core/StateReducer` | PiKVM sends partial updates; this merges them into one `KvmState` |
| `core/HidInput` | One place through which all input goes: sticky keys, shortcut key, pacing of moves, releasing everything on disconnect |
| `core/TouchEngine`, `Viewport` | Gestures and zoom, without Android, so the timing can be tested |
| `core/Janus` | Signalling for PiKVM's WebRTC plugin |
| `core/Macro` | Scripts in the web interface's format |
| `app/session/ActiveSession` | One connection, implementing the `Kvm` interface that the screens see |
| `app/session/SessionService` | Keeps the microphone, camera and transfers going in the background |
| `app/session/AppLock` | When the fingerprint lock closes |
| `app/media` | The three players, camera frames, audio routes |
| `app/ui` | Screens and panels. They know only `Kvm`, so tests and screenshots use a fake one |

## Things that aren't obvious

- **The camera must match exactly.** PiKVM throws away frames that aren't the size the computer asked for. `ExactSizeProcessor` crops, turns and scales every frame, and WebRTC's own scaling is kept out.
- **H.264 Baseline only.** PiKVM reads the picture size from the stream and understands only the Baseline profile. The WebRTC library leaves the profile to the phone, so `H264EncoderFactory` sets it. It also uses Android's software encoder when there is no hardware one; without any encoder WebRTC drops the whole connection.
- **Everything about a WebRTC connection runs on one thread.** Its objects point to native memory, and touching one after it is freed crashes the app.
- **Janus trickles.** PiKVM's addresses arrive after the offer, or before we have processed it, so early ones wait in a queue.
- **A new offer for every change.** Turning the microphone on, or the computer opening the webcam, means reconnecting the media. The web interface does the same.
- **Stereo** needs `stereo=1` added to our answer.
- **Late timers.** When the phone is busy, a finger may already have lifted when the hold timer fires. `ScreenArea` checks for waiting events first, otherwise clicks turn into right clicks.
- **`org.jni_zero` must survive shrinking** or the release build crashes as WebRTC loads. `scripts/check-apk.sh` checks that.
- `KeyTable.kt` is generated from kvmd's `keymap.csv`.
