# Dependency stack review

Versions are **pinned** in `gradle/libs.versions.toml` and were not changed for novelty. Status of each claim:

| Item | Status |
|---|---|
| Release tags exist upstream: Kotlin v2.0.21, KSP 2.0.21-1.0.28, Dagger 2.52, Coil 2.7.0, kotlinx.coroutines 1.9.0, SMBJ v0.13.0, Gradle v8.10.2, BC r1rv78v1, SLF4J v2.0.16, JUnit r4.13.2 | **verified** with `git ls-remote` |
| Artifacts resolve from Maven Central / Google Maven (AGP 8.7.2, Compose BOM 2024.10.01, Room 2.6.1, WorkManager 2.9.1, DataStore 1.1.1, Navigation 2.8.3, Lifecycle 2.8.7, Activity 1.9.3, Core 1.13.1, androidx.hilt 1.2.0) | **not verified** (repositories unreachable here). First `./gradlew build` will tell |
| Gradle 8.10.2 ≥ AGP 8.7's minimum (8.9); JDK 17; compileSdk/targetSdk 35 supported by AGP 8.7 | believed correct (AGP release notes), untested |
| KSP version string must equal the Kotlin version prefix (2.0.21-…) | satisfied; tag verified |
| Hilt 2.52 supports Kotlin 2.0 and KSP; `androidx.hilt` 1.2.0 compiler via KSP | believed correct, untested |
| Room 2.6.1 with KSP1 on Kotlin 2.0.21 (KSP2 support arrived in Room 2.7) | believed correct, untested; `ksp.useKSP2` is NOT enabled |
| Compose: Kotlin 2.0 uses the `org.jetbrains.kotlin.plugin.compose` plugin; BOM 2024.10.01 needs compileSdk ≥ 34 | believed correct, untested |
| WorkManager 2.9.x: `Configuration.Provider.workManagerConfiguration` is a property; default initializer removed in the manifest | matches the code, untested |
| Module graph: `:app → :core,:transfer,:smb`; `:transfer → :core`; `:smb → :core` (SMBJ, BC, SLF4J declared once, in `:smb`); `:smb` tests additionally use `:transfer` | checked by reading the build files; the JVM modules compiled and tested outside Gradle |
| Kotlin 2.0.21 compiles `core`, `transfer`, `smb` and their tests | **verified** (standalone `kotlinc` 2.0.21) |

Run `./gradlew dependencyUpdates` (ben-manes plugin) and a licence report before releases; keep `THIRD_PARTY_LICENSES.md` and `tools/gen-licenses.sh` current.
