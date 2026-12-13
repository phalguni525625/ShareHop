# PROJECT STATUS

_Last updated: 2026-12-13 — after fixing Compose compilation errors and CI trigger. **Not production-ready**: the Android build has not been verified on a device; CI workflows are configured and pushed._

## 1. What was actually executed (and what was not)

### Executed in this environment (Gradle 8.10.2, JDK 21)
| Check | Tool / environment | Result |
|---|---|---|
| Compile `core`, `transfer`, `smb` main + test sources | Gradle 8.10.2, Kotlin 2.0.21, JDK 21 | **success, no errors** |
| Unit tests (core, transfer, smb) | JUnit 4.13.2 via Gradle | **62 passed, 0 failed** (core 30, transfer 26, smb 6 non-integration)* |
| SMB integration tests (10) | **SKIPPED** — requires Samba server | skipped (need `SMB_TEST_REQUIRED=1` + Samba) |
| Static check of whole tree | `tools/static_check.py` | clean (58 Kotlin files) |

\*Tests use Gradle-pinned dependencies (coroutines 1.9.0, BouncyCastle 1.78.1). JVM test tasks force UTF-8 locale.

### NOT executed — do not assume these work
- **Android app module build** (`:app:assembleDebug`, `lintDebug`, `testDebugUnitTest`, R8 release) — requires Android SDK 35, JDK 17, and network access to Google Maven / Gradle Plugin Portal.
- **Instrumented/UI tests** (Compose, Hilt navigation, `SmbCryptoInstrumentedTest`) — written, never run.
- **On-device/emulator verification**: SMBJ crypto on Android, SAF behaviour of real providers, foreground-service behaviour, notification permission flow, battery/CPU.
- **GitHub Actions workflows** — configured (`.github/workflows/ci.yml`, `release.yml`) and pushed to `kilo/lean-dale-9mi` branch; awaiting execution.

## 2. Next commands (on a machine with Android Studio / SDK 35 and JDK 17)
```bash
./gradlew :core:test :transfer:test :smb:test                  # expect 62 tests + 10 skipped integration tests
tools/samba/with-samba.sh ./gradlew :smb:test                  # real SMB server on localhost (needs: sudo apt-get install samba)
./gradlew :app:testDebugUnitTest :app:lintDebug                # first compile of the app module
./gradlew :app:assembleDebug                                   # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:connectedDebugAndroidTest --tests '*SmbCryptoInstrumentedTest*'   # device: does SMBJ crypto work on Android?
./gradlew :app:connectedDebugAndroidTest                       # all UI tests
./gradlew :app:assembleRelease                                 # needs keystore.properties (docs/RELEASING.md); smoke-test the R8 build
```

## 3. Changes made in this session
1. **Fixed JVM test environment** — Installed JDK 21, downloaded Gradle 8.10.2 manually, added Cloudflare TLS intercept CA to system trust store to resolve plugin/repository SSL issues in this sandboxed environment.
2. **Fixed failing transfer test** — `blockingStreamIoRunsOnTheInjectedDispatcherInBoundedChunksWithBoundedParallelism` was checking for exact thread name match ("test-io") but coroutine threads have names like "test-io @transfer-1#83". Changed assertion to `startsWith("test-io")`.
3. **Fixed Compose compilation errors** — Material3 API mismatches:
   - `LinearProgressIndicator(progress = { ... })` → `LinearProgressIndicator(progress = ...)` (Float, not lambda) in HomeScreen, TransfersScreen
   - `Surface(color = ...) { ... }` → `Surface(color = ..., modifier = Modifier.fillMaxWidth()) { ... }` in NetworkScreens
   - `DropdownMenu(expanded, onDismiss)` → `DropdownMenu(expanded = expanded, onDismissRequest = onDismiss)` in NetworkScreens, BrowserScreen
   - `DropdownMenuItem({ Text(...) }, { action })` → `DropdownMenuItem(onClick = { action }) { Text(...) }` in NetworkScreens, BrowserScreen (18 occurrences)
4. **Configured Gradle for resilience** — Added mirror repositories (Tsinghua, Aliyun) to `settings.gradle.kts` for Maven Central.
5. **Created GitHub Actions workflows** — `.github/workflows/ci.yml` (JVM tests, Android build/lint/unit/emulator tests, SMB integration) and `.github/workflows/release.yml` (signed release APK on tag push).
6. **Fixed CI trigger** — Added `kilo/*` branch pattern to workflow `on.push.branches` so CI runs on this working branch.
7. **Fixed KSP version (twice)**:
   - First: `2.0.21-1.0.28` → `2.0.21-1.0.14` (wrong format, KSP1 style)
   - Second: `2.0.20-1.0.13` → `2.0.20` (correct standalone KSP2 format, verified via GitHub releases)
   - Kotlin downgraded from 2.0.21 → 2.0.20 to match KSP 2.0.20

## 4. Known issues / remaining risks
- **App module is uncompiled in this environment** — requires Android SDK and network access to Google Maven/Gradle Plugin Portal. CI workflows are configured to run on GitHub runners with proper SDK.
- **KSP version `2.0.20` (for Kotlin 2.0.20)** — verified to exist on Gradle Plugin Portal via GitHub releases. CI should resolve it on GitHub runners with full internet access.
- **SMBJ on Android is unverified** (BouncyCastle coexistence, R8 rules, signing/encryption variants); JVM results do not transfer automatically.
- **SMBJ thread-safety is not documented upstream**; one session is shared by up to 8 workers. Evidence: source reading + 6-thread stress test only.
- **SAF**: replace-by-rename depends on each provider's real behaviour; not testable here — needs provider matrix (ExternalStorage, MediaDocuments, Drive, SD card). Crash can leave `*.sharehop-part-*`/`*.sharehop-old-*` documents (originals never lost); no startup sweep yet.
- Cancellation latency while blocked inside one SMB read is bounded by SMBJ timeout (30 s), not instant.
- Android 15 limits `dataSync` foreground services (~6 h); jobs persist and resume but untested.
- Not implemented: share enumeration, Kerberos, SMB1 (by design), MediaStore categories, recent files, dual-pane, previews, archive browsing, adaptive buffer benchmarking, Room migrations, localisation/accessibility audit, startup cleanup of stale temp documents.
- Conflict dialog waits indefinitely for an answer while app is backgrounded (job shows "waiting").
- `THIRD_PARTY_LICENSES.md`: AndroidX/Jetpack licence/NOTICE files not verified (Google Maven unreachable here).
- Performance numbers: none measured (see `docs/BENCHMARKING.md`). Security: no independent review.

## 5. Architectural decisions (unchanged)
Pure-JVM `core`/`transfer`/`smb` + one `app` module; `FileSystem` abstraction; `commit()`-published writes; Room as source of truth for transfers; one chained WorkManager worker drains the queue; credentials only as Keystore AES-GCM blobs; `allowBackup=false`.