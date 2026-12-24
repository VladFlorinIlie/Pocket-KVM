# Testing

| What | Command | Needs |
|---|---|---|
| Protocol, input, gestures, macros | `./gradlew :core:test` | JDK 21 |
| Android: screens and settings | `./gradlew :android:testDebugUnitTest` | Android SDK |
| Android: screenshots into `android/screenshots` | `./gradlew :android:recordRoborazziDebug` | Android SDK |
| Android: a finished APK | `scripts/check-apk.sh <apk>` | Android SDK |
| Desktop: screens, keyboard routing, storage, terminal, and screenshots into `desktop/screenshots` | `./gradlew :desktop:test` | JDK 21 |
| Windows: the system's own functions, such as hook, hotkey, encryption, media libraries | `gradlew :desktop:test` | On Windows; skipped elsewhere |
| Desktop: the finished program. Loads all machine code and opens the window | `scripts\check-program.ps1 <exe>`, on Linux `scripts/check-program.sh <program>` | The system it is for |
| Both against PiKVM's real server code | `testing/run-integration.sh` | Linux, see below |
| Desktop: with other models, from a V0 without virtual drive and H.264 to a V4 Plus, and without the add-on | `testing/run-models.sh` | Linux, see below |
| Android app against PiKVM's server, with the add-on and without it. No emulator | `testing/run-android.sh` | Linux, Android SDK, see below |
| The add-on's page for a browser, in Chrome | `testing/run-page.sh` | Linux, see below |
| The add-on: random messages to its MTP program | `pikvm/kvmd-mtp/umtprd/fuzz.sh` | Linux, gcc |

No phone, emulator or PiKVM is needed for any of these. The screenshots show every screen with made-up data and are only there to
be looked at, so Git ignores them. Those in the README are copies in `docs/images`.

## A PiKVM without the hardware

`testing/up.sh` starts PiKVM's own server (`kvmd`), its Janus plugin, the media server and `ttyd`, with fake hardware behind
them. The virtual drive is PiKVM's own code too, on ordinary folders,
one of which stands for PiKVM's memory. Log in at https://localhost:8443 with `admin` / `admin`, from an app or a browser. Stop it with `testing/up.sh down`.

It needs Debian or Ubuntu, also inside WSL 2, and the packages listed at the top of the script. The first start downloads and
builds PiKVM's parts at a known version.

### When PiKVM gets an update

Once a week GitHub runs these tests against the newest release of `kvmd` instead, and sends you a mail if something fails: then an update of PiKVM doesn't get along with
the apps or the add-on. To do it at once, use **Actions › Tests › Run workflow**, or here `KVMD_REF=v4.247 testing/run-integration.sh` with the version you want. Once a new version passes, put
it into `testing/up.sh` as the known one.

This covers PiKVM's API, its switches and list for the USB port, its login check, and the virtual drive. It has no USB port and none of PiKVM's own web server configuration, so for the add-on
also look at a real PiKVM, see [below](#by-hand-before-a-release).

### What it tests

`testing/run-integration.sh` tests `core` against it, which both apps use, and then the whole desktop app: colours in the picture,
the tone in the computer's sound, a tone sent through the microphone and its silence when muted, the size and profile of every
webcam frame, files, the virtual drive, the USB stick made of files, whole turns of the file exchange, the shared folder with the add-on's own rules for the web server, the terminal, and that memory stays level. `testing/sound.sh` gives it a virtual loudspeaker and microphone.

| To | Do |
|---|---|
| See the input that arrived | `curl -u admin:admin http://localhost:8080/api/test/events` (`-X DELETE` clears it) |
| Drop all connections | `curl -u admin:admin -X POST http://localhost:8080/api/test/drop` |
| Get another model | `KVMD_TEST_MODEL=v2-hdmiusb-rpi4 testing/up.sh`, with the names in kvmd's `configs/kvmd/main` |
| Get a PiKVM without the add-on | `KVMD_TEST_ADDON=no testing/up.sh` |
| Get a PiKVM Switch | `KVMD_TEST_PORTS=4 testing/up.sh` |
| Turn on two-factor login | `KVMD_TEST_TOTP=<secret> testing/up.sh` |
| Go easy on a slow emulator | `KVMD_TEST_LIGHT=1 testing/up.sh` |
| Hear the microphone | It is written to `/tmp/pocketkvm-test/mic.raw`: `ffplay -f s16le -ar 48000 -ch_layout stereo mic.raw` |
| Play a computer that opens the webcam | `testing/.kvmd/hostcam 1280 720 30 60 cam.h264` |
| Run the desktop app without packaging it | `./gradlew :desktop:run`. On Windows it also takes the keyboard |

`testing/run-page.sh` opens the add-on's page in Chrome and uses it as a person would. `PICTURES=<folder>` keeps screenshots.

From an Android emulator the address is `https://10.0.2.2:8443`.

## By hand before a release

With a real PiKVM. On a phone:

1. Video, sound, microphone and camera together for ten minutes, with the screen off for a part of it
2. Turning the phone while the camera is on
3. Switching between Wi-Fi and mobile data
4. Headset in and out while the microphone is on

On a PC:

1. Video, sound, microphone and camera together for ten minutes, some of it with the window closed
2. Headset in and out while the microphone is on
3. Alt Tab and the Windows key, in a window and in full screen
4. Two screens with different scaling: full screen, the small window, and moving between them
5. Locking Windows and coming back
6. An image as CD and then as USB stick, each time looking at what the other computer shows
7. One turn of the file exchange with Windows on the other side: give, change a file there, eject, take back
8. The shared folder with Windows on the other side: copy a file each way, stop and start it twice, and look at keyboard and mouse after each
9. Everything under **USB port** off and on, and whether the other computer sees it go and come back
10. After an update of PiKVM: whether the shared folder still works, and what `journalctl -u kvmd-mtp-guard` says
