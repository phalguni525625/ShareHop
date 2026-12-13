# Releasing
1. Update `versionName/versionCode` in `app/build.gradle.kts`, `CHANGELOG.md`.
2. Create a keystore (`keytool -genkeypair ...`), keep it out of git. Create `keystore.properties` (git-ignored): `storeFile`, `storePassword`, `keyAlias`, `keyPassword`.
3. `./gradlew :core:test :transfer:test :smb:test :app:testDebugUnitTest :app:lintRelease :app:assembleRelease`
4. Output: `app/build/outputs/apk/release/app-release.apk`; verify with `apksigner verify --print-certs`.
5. Smoke-test the **release** (R8) build against a real SMB server, including login, browse, transfer.
Reproducible builds: not yet verified; pin the JDK (17) and Gradle (wrapper) and compare APK contents with `diffoscope` across two builds.
