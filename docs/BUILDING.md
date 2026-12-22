# Building and releasing

You need JDK 21, for example [Temurin](https://adoptium.net). On Windows write `gradlew` instead of `./gradlew`.

## Android

You also need the Android SDK with `platforms;android-37.2`. Android Studio brings both. Without an SDK (`ANDROID_HOME`, or
`sdk.dir` in `local.properties`), Gradle leaves the Android app out.

```sh
./gradlew :android:assembleDebug      # installs next to the release version
./gradlew :android:assembleRelease    # android/build/outputs/apk/release/
```

### Signing

Android installs an update only if it is signed with the same key. Without your own key, release builds are signed with the
debug key of your computer.

Create a key once, in the project folder:

```sh
keytool -genkeypair -keystore release.jks -alias pocketkvm -keyalg RSA -keysize 4096 -validity 10000
```

and describe it in `keystore.properties`:

```properties
storeFile=release.jks
storePassword=...
keyAlias=pocketkvm
keyPassword=...
```

Git ignores both files. **Back them up somewhere safe.** If you lose the key, everyone has to uninstall the app before they
can install your next version.

## Windows

| Command | Result, in `windows\build\windows` |
|---|---|
| `gradlew :windows:run` | Starts the app without building a program |
| `gradlew :windows:program` | `program\Pocket KVM\Pocket KVM.exe`, with its own small Java |
| `gradlew :windows:portableZip` | The same as a zip, in `release` |
| `gradlew :windows:installer` | The installer, in `release`. Needs the [WiX Toolset 3](https://github.com/wixtoolset/wix3/releases) in `PATH` |

Add `-PappVersionName=1.2.0` to set the version. All but the first have to run on Windows, because `jpackage` builds only for
the system it runs on.

SmartScreen warns when somebody runs a new download without a code signing certificate. A certificate costs money every year;
open source projects can apply for a free one at [SignPath](https://signpath.org). The app works the same without.

## Releases on GitHub

`.github/workflows/release.yml` runs when you push a tag that contains `release`. The tag says what gets built:

| Tag | Releases |
|---|---|
| `release-1.2.0` | Both apps |
| `android-release-1.2.0` | Only the Android app |
| `windows-release-1.2.0` | Only the Windows app |

```sh
git tag release-1.2.0
git push origin release-1.2.0
```

It tests, builds and publishes the files with checksums. If one of the two apps fails, nothing is published. The version comes
from the numbers in the tag, and Android's internal version code from the number of commits.

The Android app needs its key. Once, under **Settings › Secrets and variables › Actions**, add:

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | The output of `base64 -w0 release.jks`. In PowerShell: `[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\release.jks"))` |
| `KEYSTORE_PASSWORD` | The password in `keystore.properties` |

The key's alias has to be `pocketkvm`, and key and keystore have to share the password. The Windows app needs no secrets.

## Tests and what they cost

`.github/workflows/tests.yml` runs on every push and pull request, on Linux and on Windows.

- **Public repository:** GitHub's standard runners are [free](https://docs.github.com/en/billing/concepts/product-billing/github-actions), Windows included, for pull requests from others too. The workflows use no larger runners, which would cost money.
- **Private repository:** the minutes come from your own monthly allowance, and Windows minutes count more than Linux ones. Pull requests from forks are skipped.
- Pull requests get no secrets and only read access. GitHub also asks for your approval before it runs one from a new contributor; you can widen that under **Settings › Actions › General**.
