# Contributing

**Bugs:** say which phone and Android version, which PiKVM model and `kvmd` version (Menu, About this PiKVM), and which
video mode. Leave out addresses, passwords and serial numbers. Report security problems privately, see [docs/SECURITY.md](docs/SECURITY.md).

**Changes:** open an issue first if it's more than a small fix. Before a pull request, run

```sh
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug
testing/run-integration.sh        # if you touched the protocol, needs Linux
./gradlew :app:recordRoborazziDebug   # if you touched the interface, and commit the new screenshots
```

GitHub runs the same tests on every pull request.

The code you send is licensed under GPL-3.0, like the rest.
