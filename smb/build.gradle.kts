import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(project(":core"))
    // SMBJ 0.13.0 already depends on bcprov-jdk18on; we pin the BouncyCastle version explicitly below.
    implementation(libs.smbj)
    implementation(libs.slf4j.api)
    runtimeOnly(libs.slf4j.nop)
    implementation(libs.bouncycastle.bcprov)
    testImplementation(project(":transfer"))   // integration tests drive the engine over a real share
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    useJUnit()
    // Unicode file-name tests need a UTF-8 file-system encoding (the JVM derives it from the locale).
    environment("LC_ALL", "C.UTF-8")
    jvmArgs("-Dfile.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8")
    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
