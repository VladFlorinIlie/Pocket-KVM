# Contributing

**Bugs:** say which phone and Android version or which Windows or Linux version, which PiKVM model and `kvmd` version (Menu, About this
PiKVM), and which video mode. Leave out addresses, passwords and serial numbers. Report security problems privately, see
[docs/SECURITY.md](docs/SECURITY.md).

**Changes:** open an issue first if it's more than a small fix. Before a pull request, run what fits:

```sh
./gradlew :core:test                     # always
./gradlew :android:testDebugUnitTest :android:lintDebug
./gradlew :android:recordRoborazziDebug  # if you touched the interface: pictures of every screen to look at
./gradlew :desktop:test                  # also makes pictures of every screen
testing/run-integration.sh               # if you touched core or the media code, needs Linux or WSL 2
```

The pictures land in `android/screenshots` and `desktop/screenshots`, which Git ignores. If you changed something visible, add
one to your pull request. The README's own are in `docs/images`.

You don't need the Android SDK to work on the desktop app. A change in `core` affects both apps; GitHub tests both on every
pull request.

The code you send is licensed under GPL-3.0, like the rest.
