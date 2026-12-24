# Third-party software

## Both apps

| | License | What for |
|---|---|---|
| [OkHttp](https://square.github.io/okhttp/) | Apache-2.0 | Network |
| Kotlin, coroutines, serialization | Apache-2.0 | |
| [kvmd](https://github.com/pikvm/kvmd) | GPL-3.0 | The key table is generated from its `keymap.csv` |

## Android

| | License | What for |
|---|---|---|
| [WebRTC](https://webrtc.org), built by [webrtc-sdk](https://github.com/webrtc-sdk/android) | BSD-3-Clause, MIT | Video, sound, microphone, camera |
| [Termux terminal-emulator](https://github.com/termux/termux-app) | Apache-2.0 | The terminal |
| AndroidX, Jetpack Compose, Material icons | Apache-2.0 | |

The WebRTC library comes as a ready-made binary from Maven Central. It is the only native code in the app. Everything else is
built from source or is Java/Kotlin bytecode from Maven Central, Google's repository, and JitPack (Termux only).

## Windows and Linux

| | License | What for |
|---|---|---|
| [WebRTC](https://webrtc.org) as [webrtc-java](https://github.com/devopvoid/webrtc-java) | BSD-3-Clause; Apache-2.0 | Video, sound, microphone, camera. Contains OpenH264 (BSD-2-Clause) |
| [FFmpeg](https://ffmpeg.org) as [JavaCPP Presets](https://github.com/bytedeco/javacpp-presets) | LGPL-3.0; Apache-2.0 | Decoding direct H.264 |
| [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform), Material icons | Apache-2.0 | The interface |
| [Skia](https://skia.org) as [Skiko](https://github.com/JetBrains/skiko) | BSD-3-Clause; Apache-2.0 | Drawing |
| [JediTerm](https://github.com/JetBrains/jediterm) | LGPL-3.0 | The terminal |
| [Aircompressor](https://github.com/airlift/aircompressor) | Apache-2.0 | Unpacking images on their way from PiKVM |
| [JNA](https://github.com/java-native-access/jna) | Apache-2.0 or LGPL-2.1 | Calling the system |
| [SLF4J](https://www.slf4j.org) | MIT | Required by JediTerm |
| [OpenJDK](https://openjdk.org) | GPL-2.0 with Classpath Exception | The Java that comes with the program |
| libva, libdrm | MIT | Needed by FFmpeg, Linux only |
| Microsoft Visual C++ runtime | [Microsoft's terms for redistribution](https://learn.microsoft.com/en-us/visualstudio/releases/2022/redistribution) | Needed by FFmpeg's connection to Java, Windows only |

Machine code comes ready-made from Maven Central and lies in the program's `native` folder. The rest is built from source or is
Java bytecode from Maven Central, Google's repository, and JetBrains' repository (JediTerm only).

## Testing

Not part of the apps: JUnit, Robolectric, Roborazzi, MockWebServer, and PiKVM's kvmd and µStreamer.

## The add-on for PiKVM

| | License | What for |
|---|---|---|
| [uMTP-Responder](https://github.com/viveris/uMTP-Responder) | GPL-3.0 | Talks to the computer. Built from source with [our changes](../pikvm/kvmd-mtp/umtprd/fixes.patch) |
| [GNU C Library](https://www.gnu.org/software/libc/) | LGPL-2.1 | Part of that program, so it runs on every PiKVM |
