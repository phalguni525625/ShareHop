# Offline JVM harness (what was used to run the tests when Gradle/Maven were unreachable)

This is **not** the project build; it only exists so the pure-JVM modules (`core`, `transfer`, `smb`) could be compiled and tested
without Maven. Use `./gradlew` wherever you can. Needs: JDK 17+ with `javac`, `kotlinc` 2.0.21 (the standalone compiler zip from
the JetBrains/kotlin GitHub release also contains a kotlinx-coroutines jar), JUnit 4 + Hamcrest jars, and for `smb` the SMBJ
0.13.0 sources compiled with `javac --release 8` together with asn-one 0.6.0, mbassador 1.3.0, slf4j-api and bcprov jars.
Edit the paths at the top of `build.sh`, then `build.sh core|coreT|transfer|transferT|smb|smbT|run <TestClass...>`.
`tools/static_check.py <repo>` checks that every `import app.sharehop.*` resolves and package names match directories
(the generated `R` class is a known false positive).
