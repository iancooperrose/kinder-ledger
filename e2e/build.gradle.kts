// Playwright end-to-end acceptance (plan Phase 10). Brings up its own throwaway compose stack
// (project "kinder-ledger-e2e", fixed ledger clock, a disposable data repo) and tears it down after.
// Not part of `check`: run with `./gradlew :e2e:test`. E2E_KEEP=1 keeps the stack for a look afterwards.
// Runs the four images: E2E_IMAGES=<tag> uses existing ones; otherwise ops/build-images.sh e2e builds them.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    testImplementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotest.assertions)
    testImplementation(libs.playwright)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.named("check") {
    setDependsOn(emptyList<Any>())
}

tasks.test {
    systemProperty("kinderledger.root", rootProject.projectDir.absolutePath)
    providers.environmentVariable("E2E_KEEP").orNull?.let { environment("E2E_KEEP", it) }
    providers.environmentVariable("E2E_IMAGES").orNull?.let { environment("E2E_IMAGES", it) }
    providers.environmentVariable("GHCR_OWNER").orNull?.let { environment("GHCR_OWNER", it) }
    // The stack and the clock are shared state: never cached, never in parallel.
    outputs.upToDateWhen { false }
    maxParallelForks = 1
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = true }
}
