# Build instructions

## Debug APK (GitHub Actions)

`.github/workflows/android-debug.yml` runs on every push to `main`, on pull requests and on demand:
`gradle :core:test` then `gradle :app:assembleDebug`. The APK is uploaded as `omniagent-debug-apk`.
The debug app installs next to a release app (id `app.omniagent.ai.debug`).

## Local build (optional)

JDK 17 and the Android SDK (platform 36). Use Gradle 8.14.3 (no wrapper jar is committed; run `gradle wrapper
--gradle-version 8.14.3` once if you want one).
```
gradle :core:test
gradle :app:assembleDebug
```

## Signed release APK

The release workflow never contains secrets; it reads them from **GitHub Secrets**.

1. Create a keystore once (keep it private, back it up; losing it means you can never update the installed app):
   ```
   keytool -genkeypair -v -keystore release.jks -alias omniagent -keyalg RSA -keysize 4096 -validity 10000
   base64 -w0 release.jks > keystore.b64       # macOS: base64 -i release.jks -o keystore.b64
   ```
2. Repository > Settings > Secrets and variables > Actions > New repository secret:

   | Secret | Value |
   |---|---|
   | `ANDROID_KEYSTORE_BASE64` | contents of `keystore.b64` |
   | `ANDROID_KEYSTORE_PASSWORD` | keystore password |
   | `ANDROID_KEY_ALIAS` | `omniagent` (the alias you used) |
   | `ANDROID_KEY_PASSWORD` | key password |

3. Delete `release.jks` and `keystore.b64` from shared places (both patterns are git-ignored; do not commit them).
4. Run **Android signed release** (Actions, manual) or push a tag: `git tag v0.1.0 && git push origin v0.1.0`.
   The workflow fails early if a secret is missing, builds with R8, verifies the signature with `apksigner`,
   uploads `omniagent-release-apk` and attaches it to a GitHub Release for tag builds.

Version code is the workflow run number; version name comes from the tag.

## Remote builds of projects the agent creates

The agent can generate an Android project in a workspace folder, push it to a GitHub repository you approve, and trigger
a GitHub Actions build. The app reports the real state (pushed, started, running, success, APK available, failed,
unknown) and never says a build succeeded without GitHub confirming it. Nothing is compiled on the phone.
