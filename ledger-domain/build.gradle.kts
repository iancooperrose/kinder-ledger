// Pure Kotlin domain: money, ages, allowance, interest, CSV codec, balances. No Spring.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    testImplementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotest.assertions)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    // Golden tests read the frozen seed (D-56) and exercise ops/init-data-repo.sh.
    systemProperty("kinderledger.root", rootProject.projectDir.absolutePath)
    inputs.file(rootProject.file("wip/export/kinder-ledger.csv"))
    inputs.file(rootProject.file("ops/init-data-repo.sh"))
}
