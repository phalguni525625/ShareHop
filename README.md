# ShareHop

Open-source Android file manager with a built-in SMB2/SMB3 client. Browse your phone and your network shares side by side and copy or move files between them without switching apps.

> **Status: pre-release. The pure-JVM modules (`core`, `transfer`, `smb`) compile and pass 72 tests, including SMB integration tests against a real Samba server. The Android app and the Gradle build have NOT been built or run.** Read [`PROJECT_STATUS.md`](PROJECT_STATUS.md) before relying on anything here; it is not production-ready.
> The name `ShareHop` and package `app.sharehop.files` are working names; collision checks (Play Store, GitHub, trademarks) are still to do.

![Home screenshot placeholder](docs/screenshots/home.png)
![Browser screenshot placeholder](docs/screenshots/browser.png)
![Transfers screenshot placeholder](docs/screenshots/transfers.png)

## Features (implemented in source, unverified on device)
- Local browsing through the Storage Access Framework (no all-files permission), list/grid, sort, filter, hidden toggle, thumbnails (Coil), multi-select.
- SMB2/SMB3 browsing (SMBJ): saved servers, Keystore-encrypted passwords, connection test, reconnect-once on drop.
- Transfer engine: phone↔SMB, SMB↔SMB, local↔local; recursive; empty folders; Unicode names; streaming I/O; bounded parallelism; progress, speed, ETA; pause/resume (SMB destinations), cancel, retry; skip/overwrite/keep-both/ask; size verification and optional SHA-256; persistence and restart recovery (Room + WorkManager foreground work).
- Copy/Move queue, rename, delete, new folder, details, share, ZIP create/extract (zip-slip and bomb protection), pinned folders, filename search (incremental recursive search, with consent on network shares).
- Material 3 light/dark, dynamic color, privacy-first (no analytics, ads, accounts).

Not included yet: share listing on a server, Kerberos, SMB1, MediaStore categories, recent files, dual-pane, benchmarks tooling, previews beyond handing files to other apps. Full list in `PROJECT_STATUS.md`.

## Build
Requirements: Android Studio (stable), JDK 17, Android SDK 35.
```bash
./gradlew :core:test :transfer:test :smb:test        # pure JVM tests, no device
./gradlew :app:testDebugUnitTest :app:lintDebug      # app unit tests + lint
./gradlew :app:assembleDebug                         # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:connectedDebugAndroidTest             # UI tests (emulator/device)
./gradlew :app:assembleRelease                       # needs keystore.properties (see docs/RELEASING.md)
```
Dependency versions in `gradle/libs.versions.toml` were chosen offline and may need bumping on first sync.

## SMB integration tests
```bash
sudo apt-get install -y samba
tools/samba/with-samba.sh ./gradlew :smb:test      # starts a disposable Samba on 127.0.0.1:1445, fails if it cannot
```
Details in `tools/samba/README.md`. On a phone, also run `./gradlew :app:connectedDebugAndroidTest --tests '*SmbCryptoInstrumentedTest*'`.

## Troubleshooting
- *Could not resolve dependency*: versions in `libs.versions.toml` may not exist; bump to the current release.
- *Duplicate class org.bouncycastle*: SMBJ and BouncyCastle are declared once, in `smb/build.gradle.kts`; do not re-declare them in `app/`.
- *Sign-in rejected*: only NTLM/guest work; check domain and that the server allows SMB2+.
- *Cannot reach server*: same network? port 445 open? some Wi-Fi guest networks block device-to-device traffic.
- *Download folder cannot be added*: Android 11+ forbids granting it; choose a subfolder.

## Documentation
`docs/ARCHITECTURE.md`, `docs/SMB_ANDROID_VERIFICATION.md`, `docs/BENCHMARKING.md`, `docs/VERSIONING.md`, `docs/RELEASING.md`, `docs/DEPENDENCIES.md`.

## License
Apache-2.0, see [LICENSE](LICENSE) and [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).
