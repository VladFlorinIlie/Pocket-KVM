# Building and releasing

You need JDK 21 and the Android SDK with `platforms;android-37.2`. Android Studio brings both.

```sh
./gradlew :app:assembleDebug      # installs next to the release version
./gradlew :app:assembleRelease    # app/build/outputs/apk/release/
```

## Signing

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

## Releases on GitHub

`.github/workflows/release.yml` runs when you push a tag that contains `release`. It tests, builds, signs and publishes the
APKs with checksums.

Once, under **Settings › Secrets and variables › Actions**, add:

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | The output of `base64 -w0 release.jks`. In PowerShell: `[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\release.jks"))` |
| `KEYSTORE_PASSWORD` | The password in `keystore.properties` |

The key's alias has to be `pocketkvm`, and key and keystore have to share the password.

Then, for each release:

```sh
git tag release-1.0.1
git push origin release-1.0.1
```

The version comes from the numbers in the tag, and Android's internal version code from the number of commits.

## Tests and what they cost

`.github/workflows/tests.yml` runs on every push and pull request.

- **Public repository:** GitHub's standard runners are [free](https://docs.github.com/en/billing/concepts/product-billing/github-actions), for pull requests from others too. The workflows use no larger runners, which would cost money.
- **Private repository:** the minutes come from your own monthly allowance, so pull requests from forks are skipped.
- Pull requests get no secrets and only read access. GitHub also asks for your approval before it runs one from a new contributor; you can widen that under **Settings › Actions › General**.
