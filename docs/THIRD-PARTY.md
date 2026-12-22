# Third-party software

| | License | What for |
|---|---|---|
| [WebRTC](https://webrtc.org), built by [webrtc-sdk](https://github.com/webrtc-sdk/android) | BSD-3-Clause, MIT | Video, sound, microphone, camera |
| [Termux terminal-emulator](https://github.com/termux/termux-app) | Apache-2.0 | The terminal |
| [OkHttp](https://square.github.io/okhttp/) | Apache-2.0 | Network |
| Kotlin, coroutines, serialization | Apache-2.0 | |
| AndroidX, Jetpack Compose, Material icons | Apache-2.0 | |
| [kvmd](https://github.com/pikvm/kvmd) | GPL-3.0 | The key table is generated from its `keymap.csv` |

The WebRTC library comes as a ready-made binary from Maven Central. It is the only native code in the app. Everything else is
built from source or is Java/Kotlin bytecode from Maven Central, Google's repository, and JitPack (Termux only).

Used only for testing, not part of the app: JUnit, Robolectric, Roborazzi, MockWebServer, and PiKVM's kvmd and µStreamer.
