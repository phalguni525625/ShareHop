# PROJECT STATUS

_Last updated: 2026-12-13 — after the review/hardening pass. **Not production-ready**: the Android build and the on-device SMB path have never been run._

## 1. What was actually executed (and what was not)

### Executed in the authoring sandbox (outside Gradle)
| Check | Tool / environment | Result |
|---|---|---|
| Compile `core`, `transfer`, `smb` main + all their test sources | standalone `kotlinc` 2.0.21 (JetBrains release zip), JDK 21, SMBJ 0.13.0 compiled from its GitHub source with `javac --release 8` | **success, no errors** |
| Unit tests | JUnit 4.13.2 (`JUnitCore`) | **62 passed, 0 failed** (core 30, transfer 26, smb 6 non-integration)* |
| SMB integration tests (10) | **Samba 4.19.5-Ubuntu** on 127.0.0.1:1445, run through `tools/samba/with-samba.sh` with `SMB_TEST_REQUIRED=1` | **10 passed**; same 16 smb tests also passed with SMBJ **0.15.0** |
| App unit test `ServerValidationTest` | the two plain-Kotlin declarations it needs were extracted from `ServerRepository.kt` and compiled with `kotlinc` (the rest of the app module cannot compile here) | **2 passed** (not run through Gradle) |
| Full run in one go | all of the above, clean recompile | **OK (72 tests)** |
| Timing flakiness | regression + engine + staged-write suites ×5, regression suite ×12 under 4-way CPU contention | all green (one flaky assertion was found and fixed; see §3) |
| Mutation check | each of 5 reintroduced bugs (source-change accounting, dropped-item accounting, folder-failure counters, final state ignoring folders, streaming off the IO dispatcher) | **each makes at least one test fail**; originals restored and green |
| Static check of the whole tree | `tools/static_check.py`: package/dir match + every `import app.sharehop.*` resolves (58 Kotlin files) | clean except the generated `R` class (expected) |
| SMBJ API verification | `javap` on SMBJ 0.13.0/0.15.0 built from source; details in `docs/SMB_ANDROID_VERIFICATION.md` | every used signature exists |
| Upstream licences / release tags | fetched from GitHub | see `THIRD_PARTY_LICENSES.md`, `docs/DEPENDENCIES.md` |

\*Tests used the `kotlinx-coroutines-core-jvm.jar` bundled in the Kotlin compiler distribution (older than the 1.9.0 pinned in Gradle; exact version not confirmed) and Ubuntu's `bcprov` 1.77 (Gradle pins 1.78.1).

### NOT executed — do not assume these work
- **Any Gradle build** (wrapper could not download Gradle; Maven/Google Maven unreachable): `:app:assembleDebug`, `lintDebug`, `testDebugUnitTest`, R8 release build. **No APK exists.**
- The Android app module was never compiled (Hilt/KSP, Room, Compose, WorkManager, SAF code are unverified beyond reading + the static import check).
- Instrumented/UI tests (Compose, Hilt navigation, `SmbCryptoInstrumentedTest`) — written, never run.
- Anything on a phone or emulator: SMBJ crypto on Android, SAF behaviour of real providers, foreground-service behaviour, notification permission flow, battery/CPU.
- GitHub Actions workflow (written, never executed). Dependency resolution of AndroidX/AGP/Compose/Room/WorkManager/Hilt-AndroidX artifacts.

## 2. Next commands (on a machine with Android Studio / SDK 35 and JDK 17)
```bash
./gradlew :core:test :transfer:test :smb:test                  # expect the same 62 tests + 10 skipped integration tests
tools/samba/with-samba.sh ./gradlew :smb:test                  # real SMB server on localhost (needs: sudo apt-get install samba)
./gradlew :app:testDebugUnitTest :app:lintDebug                # first compile of the app module: expect fixes here
./gradlew :app:assembleDebug                                   # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:connectedDebugAndroidTest --tests '*SmbCryptoInstrumentedTest*'   # device: does SMBJ crypto work on Android?
./gradlew :app:connectedDebugAndroidTest                       # all UI tests
./gradlew :app:assembleRelease                                 # needs keystore.properties (docs/RELEASING.md); smoke-test the R8 build
```

## 3. Review pass: what changed (priority order)
1. **Data loss (SAF overwrite)** — the old sequence deleted the user's file *before* renaming the temp file; a failed rename (many providers don't support it) destroyed the original. New core `StagedWrite`/`SafeReplace`: refuses the overwrite before any bytes move when the provider doesn't advertise rename; otherwise original→backup, temp→final, delete backup, with rollback; if rollback also fails both files are preserved and the error says where (`ReplaceIncomplete`); the swap is non-cancellable; short writes are detected; new files are deleted again on abort. **Not atomic and documented as such.** `SafFileSystem` is now a thin adapter. Tests (13, fake provider): success, fail-fast without rename, temp not renamable, backup rename fails, final rename fails → restored, rollback fails → both preserved, backup delete fails, short write, abort/cancel, cancellation during commit. Also: temp files now use `.sharehop-part` (a user's own `x.part` was previously truncated/deleted by us), `discardPartial` replaces a hack that opened sessions to delete files.
2. **Accounting** — folder failures were dropped from the final state (job showed COMPLETED) and `itemDropped` was also applied to folders, decrementing file counts/bytes; `ItemStats.failedDirs`, `TransferJob.skippedItems`, job `error` summary ("1 file(s) and 1 folder(s) failed. First: …"); trackers receive each item's persisted bytes so recovered/changed/failed items don't double count; unknown sizes no longer corrupt totals; the 2-second progress flush used to rewrite the whole job row and could overwrite a concurrent pause/cancel → `updateProgress` writes counters only (also in Room). 13 regression tests incl. live-progress sampling (injectable `progressIntervalMs`); every one mutation-checked.
3. **Streaming I/O** — copy loop and checksum read-back run in one `withContext(io)` per file (injectable dispatcher); no per-chunk switching; verified by a test that records thread names, chunk sizes (never above the buffer, so no whole-file buffering) and concurrent open streams (≤ the setting). Off the main thread now: ZIP create/extract (ran on `viewModelScope`/Main), Keystore encrypt/decrypt, `StatFs`, SMB `close()`, cache cleanup; `runCatching` that swallowed cancellation removed.
4. **SMB** — see `docs/SMB_ANDROID_VERIFICATION.md`. Fixed: leaked temp-file handle when open/`setLength` failed, short-write detection, resume fallback when the partial file vanishes, rename uses explicit option sets, mapper uses real SMBJ exception types (`TransportException` is an `IOException`, `SMB1NotSupported`, guest-signing, DFS) and never swallows cancellation, BouncyCastle declared once, `SmbCryptoProbe` + instrumented test added.
5. **Build/release** — SMBJ/BC declared once in `:smb` (the app-level `exclude` did not apply to the transitive copy); JVM test tasks force a UTF-8 locale (Unicode tests failed in a POSIX-locale sandbox); CI now has wrapper validation, licence-asset freshness, JVM tests, **required** Samba integration, Android build/lint/unit, emulator tests; licence files verified and an in-app licence screen added (MIT notices must ship with the binary).

## 4. Known issues / remaining risks
- **App module is uncompiled** — expect compile errors on first build (Compose/Hilt/Room wiring was only read-checked).
- **SMBJ on Android is unverified** (BouncyCastle coexistence, R8 rules, signing/encryption variants); JVM results do not transfer automatically.
- **SMBJ thread-safety is not documented upstream**; one session is shared by up to 8 workers. Evidence: source reading + 6-thread stress test only.
- **SAF**: replace-by-rename depends on each provider's real behaviour (e.g. a provider may rename to a different display name); not testable here — needs a provider matrix (ExternalStorage, MediaDocuments, Drive, SD card). A crash can leave `*.sharehop-part-*`/`*.sharehop-old-*` documents (originals are never lost); there is no startup sweep yet.
- Cancellation latency while blocked inside one SMB read is bounded by the SMBJ timeout (30 s), not instant.
- Android 15 limits `dataSync` foreground services (~6 h); jobs persist and resume but this is untested.
- Not implemented: share enumeration, Kerberos, SMB1 (by design), MediaStore categories, recent files, dual-pane, previews, archive browsing, adaptive buffer benchmarking, Room migrations, localisation/accessibility audit, startup cleanup of stale temp documents.
- Conflict dialog waits indefinitely for an answer while the app is backgrounded (job shows "waiting").
- `THIRD_PARTY_LICENSES.md`: AndroidX/Jetpack licence/NOTICE files not verified (Google Maven unreachable).
- Performance numbers: none measured (see `docs/BENCHMARKING.md`). Security: no independent review.

## 5. Architectural decisions (unchanged)
Pure-JVM `core`/`transfer`/`smb` + one `app` module; `FileSystem` abstraction; `commit()`-published writes; Room as source of truth for transfers; one chained WorkManager worker drains the queue; credentials only as Keystore AES-GCM blobs; `allowBackup=false`.
