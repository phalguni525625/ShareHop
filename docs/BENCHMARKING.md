# Benchmarking plan

No numbers have been measured. Do not publish figures without the full environment below.

## Environment to record
Device model/SoC/RAM, Android version, app build, SMB server software + version, server disk type, router/Wi-Fi standard and channel, signal strength, test dataset.

## Datasets (generate, do not commit)
- `many-small`: 10,000 × 4 KiB files in 100 folders
- `mixed`: 1,000 files 1 KiB–50 MiB
- `large`: 1 × 4 GiB, 1 × 12 GiB (overflow/offset check)
- `huge-dir`: 50,000 empty files in one folder (listing/scroll)

## Measurements
| Metric | Tool |
|---|---|
| Cold/warm start | `adb shell am start -W` (≥10 runs, median) |
| Browse memory | Android Studio Profiler / `dumpsys meminfo` while scrolling `huge-dir` |
| Directory render time | Macrobenchmark `FrameTimingMetric` |
| Throughput (up/down) | engine job wall time vs bytes, buffer sizes 64K–1M, concurrency 1–4, 3 runs each |
| UI jank during transfer | Macrobenchmark scroll while a transfer runs |
| Wi-Fi drop recovery | toggle airplane mode mid-transfer; record time to resume and final SHA-256 |
| Process death recovery | `adb shell am kill` mid-transfer; confirm resume or safe restart |
| Battery/CPU | `dumpsys batterystats`, 10-minute sustained transfer |

Buffer size is a user setting; adaptive sizing from benchmarks is **not implemented**. Use results here to choose defaults.

## Results
_(empty — fill in with real measurements)_
