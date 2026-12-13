# Third-party components and licence obligations

ShareHop is licensed under **Apache-2.0** (see `LICENSE`). Components that end up in the APK:

| Component | Purpose | Licence | Copyright notice | Verified how |
|---|---|---|---|---|
| SMBJ `com.hierynomus:smbj` 0.13.0 | SMB2/SMB3 client | Apache-2.0 | Copyright (C) 2016 - SMBJ Contributors | `LICENSE_HEADER` in the upstream v0.13.0 source (the repo has no top-level LICENSE file; the header states Apache-2.0) |
| asn-one `com.hierynomus:asn-one` 0.6.0 (via SMBJ) | ASN.1 encoding | Apache-2.0 | Copyright Hierynomus / contributors | `LICENSE` in upstream v0.6.0 |
| MBassador `net.engio:mbassador` 1.3.x (via SMBJ) | event bus | **MIT** | Copyright (c) 2012 Benjamin Diedrichsen | `LICENSE` in upstream 1.3.0 |
| Bouncy Castle `bcprov-jdk18on` 1.78.1 | crypto algorithms for SMBJ (MD4, HMAC, AES-CMAC/GCM/CCM) | **MIT** (Bouncy Castle licence) | Copyright (c) 2000-2026 The Legion of the Bouncy Castle Inc. | upstream `LICENSE.html` |
| SLF4J `slf4j-api`, `slf4j-nop` 2.0.16 | logging facade (no output) | **MIT** | Copyright (c) 2004-2022 QOS.ch Sarl (Switzerland) | upstream `LICENSE.txt` |
| Kotlin stdlib, kotlinx.coroutines | language runtime | Apache-2.0 | JetBrains s.r.o. and contributors | upstream `LICENSE.txt` |
| Dagger / Hilt | dependency injection | Apache-2.0 | Copyright The Dagger Authors | upstream `LICENSE.txt` |
| Coil | image loading | Apache-2.0 | Copyright Coil Contributors | upstream `LICENSE.txt` |
| AndroidX (Core, Activity, Lifecycle, Navigation, Room, WorkManager, DataStore, Compose, Material 3, Hilt-AndroidX) | UI/infra | Apache-2.0 | Copyright The Android Open Source Project | **not verified** (artifacts are on Google Maven, unreachable when this was written); standard AndroidX licence |

Test-only (not shipped): JUnit 4 (EPL-1.0, upstream `LICENSE-junit.txt`). Samba is used only as a throw-away test server in CI/dev and is not distributed.

## Obligations and how they are met
* **Apache-2.0 (section 4)**: ship a copy of the licence — `LICENSE` is in the repo and the full text is included in the in-app licence screen (`app/src/main/assets/third_party_licenses.txt`, Settings → Open-source licences). If any dependency ships a `NOTICE` file its contents must be reproduced there: **to verify** with a dependency-licence report (`./gradlew` + licence plugin) on the first successful build.
* **MIT (Bouncy Castle, SLF4J, MBassador)**: the copyright notice and permission text must accompany the binary: included in the same asset (text below).
* **Source offer / copyleft**: none of the shipped components is GPL/LGPL/AGPL. If SMBJ is ever replaced (e.g. by JCIFS-ng, LGPL) this section must be redone.
* Regenerate the asset with `tools/gen-licenses.sh` after any dependency change; CI fails if it is stale.

## MIT licence text (applies to Bouncy Castle, SLF4J and MBassador, each with its own copyright line above)
Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
