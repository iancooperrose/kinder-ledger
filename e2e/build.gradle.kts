// Playwright end-to-end tests against the running compose stack (Phase 10).
// Not part of `check`: run explicitly with `./gradlew :e2e:test` once the stack is up.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    testImplementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotest.assertions)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.named("check") {
    setDependsOn(emptyList<Any>())
}
