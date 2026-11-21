import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.jte)
}

dependencies {
    implementation(platform(SpringBootPlugin.BOM_COORDINATES))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.security)
    implementation(libs.jackson.kotlin)
    implementation(libs.kotlin.reflect)
    implementation(libs.jte.spring)
    implementation(libs.jte.kotlin)
    // HTMX and Pico are served from the jar; no CDN (D-74).
    runtimeOnly(libs.htmx)
    runtimeOnly(libs.pico)

    testImplementation(platform(SpringBootPlugin.BOM_COORDINATES))
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.security.test)
    testImplementation(libs.kotest.assertions)
    testImplementation(libs.wiremock)
    testRuntimeOnly(libs.junit.launcher)
}

// Templates are compiled to classes at build time; a template error fails the build.
jte {
    sourceDirectory.set(file("src/main/jte").toPath())
    contentType.set(gg.jte.ContentType.Html)
    generate()
}

tasks.test {
    // Stub fixtures are checked against the API's committed OpenAPI snapshot.
    systemProperty("kinderledger.root", rootProject.projectDir.absolutePath)
    inputs.file(rootProject.file("ledger-api/src/test/resources/openapi-snapshot.json"))
}

tasks.bootJar { archiveFileName.set("ledger-ui.jar") }
tasks.jar { enabled = false }
