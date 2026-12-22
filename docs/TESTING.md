# Testing

| What | Command | Needs |
|---|---|---|
| Protocol, gestures, macros | `./gradlew :core:test` | JDK |
| Screens and settings | `./gradlew :app:testDebugUnitTest` | Android SDK |
| Screenshots into `app/screenshots` | `./gradlew :app:recordRoborazziDebug` | Android SDK |
| Against PiKVM's real server code | `testing/run-integration.sh` | Linux, see below |
| A finished APK | `scripts/check-apk.sh <apk>` | Android SDK |

No phone, emulator or PiKVM is needed for any of these.

## A PiKVM without the hardware

`testing/up.sh` starts PiKVM's own server (`kvmd`), its Janus plugin, the media server and `ttyd`, with fake hardware behind
them. Log in at https://localhost:8443 with `admin` / `admin`, from the app or a browser. Stop it with `testing/up.sh down`.

It needs Debian or Ubuntu and the packages listed at the top of the script. The first start downloads and builds PiKVM's parts
at a known version; set `KVMD_REF` and `USTREAMER_REF` to `master` to try the newest.

| To | Do |
|---|---|
| See the input that arrived | `curl -u admin:admin http://localhost:8080/api/test/events` (`-X DELETE` clears it) |
| Drop all connections | `curl -u admin:admin -X POST http://localhost:8080/api/test/drop` |
| Get a PiKVM Switch | `KVMD_TEST_PORTS=4 testing/up.sh` |
| Turn on two-factor login | `KVMD_TEST_TOTP=<secret> testing/up.sh` |
| Go easy on a slow emulator | `KVMD_TEST_LIGHT=1 testing/up.sh` |
| Hear the microphone | It is written to `/tmp/pocketkvm-test/mic.raw`: `ffplay -f s16le -ar 48000 -ch_layout stereo mic.raw` |
| Play a computer that opens the webcam | `testing/.kvmd/hostcam 1280 720 30 60 cam.h264` |

From an Android emulator the address is `https://10.0.2.2:8443`.

## What only a real device shows

Smoothness and delay, echo cancelling, hardware video encoders, Bluetooth headsets, and how a
phone maker's Android treats apps in the background. Try these on a phone with a real PiKVM before a release:

1. Video, sound, microphone and camera together for ten minutes, with the screen off for a part of it
2. Turning the phone while the camera is on
3. Switching between Wi-Fi and mobile data
4. Headset in and out while the microphone is on
