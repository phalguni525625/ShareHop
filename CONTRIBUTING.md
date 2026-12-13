# Contributing

Thanks for helping! Please read `PROJECT_STATUS.md` first: it lists what is verified and what is not.

## Setup
1. Android Studio (current stable) with Android SDK 35, JDK 17.
2. `./gradlew :core:test :transfer:test :smb:test` runs the pure-JVM tests with no device.
3. `./gradlew :app:assembleDebug` builds a debug APK; `./gradlew :app:connectedDebugAndroidTest` needs an emulator or device.

## Architecture rules
- `core`, `transfer`, `smb` are pure JVM modules. Keep Android types out of them so logic stays unit-testable.
- All SMBJ usage stays in `smb/`. UI never talks to SMBJ.
- Never block the main thread; file-system implementations switch to IO dispatchers themselves.
- Never log or persist passwords. Error messages must not contain credentials.
- A transfer is only "done" after commit and verification. Do not add code paths that report success early.

## Pull requests
Small, focused, with tests. Follow `.editorconfig`. Use Conventional Commit style titles (`feat:`, `fix:`, `docs:`).
By contributing you agree your contribution is licensed under Apache-2.0.
