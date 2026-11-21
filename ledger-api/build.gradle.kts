import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.spring.boot)
}

dependencies {
    implementation(platform(SpringBootPlugin.BOM_COORDINATES))
    implementation(project(":ledger-domain"))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.spring.boot.starter.security)
    implementation(libs.spring.boot.starter.oauth2.resource.server)
    implementation(libs.spring.boot.starter.flyway)
    implementation(libs.jackson.kotlin)
    implementation(libs.kotlin.reflect)
    implementation(libs.jgit)
    implementation(libs.jgit.ssh)
    implementation(libs.springdoc)
    runtimeOnly(libs.flyway.postgresql)
    runtimeOnly(libs.postgresql)

    testImplementation(platform(SpringBootPlugin.BOM_COORDINATES))
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.testcontainers)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.junit)
    testImplementation(libs.kotest.assertions)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    // Integration tests seed a temp data repo from the frozen seed (D-56).
    systemProperty("kinderledger.root", rootProject.projectDir.absolutePath)
    inputs.file(rootProject.file("wip/export/kinder-ledger.csv"))
    // ./gradlew :ledger-api:test -Dkinderledger.updateSnapshots=true rewrites the OpenAPI snapshot.
    systemProperty("kinderledger.updateSnapshots", providers.systemProperty("kinderledger.updateSnapshots").getOrElse("false"))
}

tasks.bootJar { archiveFileName.set("ledger-api.jar") }
tasks.jar { enabled = false }
