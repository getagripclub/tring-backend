buildscript {
    // CVE-2025-48924: remove when the Spring Boot plugin no longer resolves vulnerable Commons Lang.
    dependencies {
        constraints {
            add("classpath", "org.apache.commons:commons-lang3:3.18.0") {
                because("CVE-2025-48924 is fixed in Commons Lang 3.18.0 or later")
            }
        }
    }
}

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.spring.dependency.management)
    alias(libs.plugins.spotless)
}

group = "club.getagrip"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.spring.boot.starter.flyway)
    implementation(libs.spring.boot.starter.security)
    implementation(libs.nimbus.jose.jwt)
    implementation(libs.tink)
    implementation(libs.google.auth)
    implementation(libs.spring.context.support)
    implementation(libs.angus.mail)
    implementation(libs.springdoc.openapi.starter.webmvc.api)
    implementation(libs.scalar.webmvc)
    implementation(libs.jackson.module.kotlin)
    implementation(libs.kotlin.reflect)
    implementation(libs.postgresql)
    runtimeOnly(libs.flyway.database.postgresql)
    testRuntimeOnly(libs.h2)
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.archunit)
    testRuntimeOnly(libs.junit.platform.launcher)
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict", "-Xemit-jvm-type-annotations")
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
    systemProperty("user.timezone", "UTC")
    inputs.property("tringTestDb", providers.environmentVariable("TRING_TEST_DB_URL").orElse(""))
    inputs.property("tringMigrationBaseline", providers.environmentVariable("TRING_TEST_BASE_MIGRATION").orElse("6"))
}

tasks.withType<JavaExec> {
    systemProperty("user.timezone", "UTC")
}

spotless {
    val ktlintEditorConfig =
        mapOf<String, Any>(
            "ktlint_code_style" to "ktlint_official",
        )
    val ktlintVersion = libs.versions.ktlint.get()
    kotlin {
        target("src/**/*.kt")
        ktlint(ktlintVersion).editorConfigOverride(ktlintEditorConfig)
    }
    kotlinGradle {
        target("*.gradle.kts")
        ktlint(ktlintVersion).editorConfigOverride(ktlintEditorConfig)
    }
    // Whitespace only. Flyway migrations are excluded: editing an applied file changes its checksum.
    format("misc") {
        target(
            "*.yml",
            "*.yaml",
            "**/*.yml",
            "**/*.yaml",
            ".github/**/*.yml",
            ".github/**/*.yaml",
            "*.sql",
            "**/*.sql",
        )
        targetExclude(
            "**/build/**",
            ".gradle/**",
            "src/main/resources/db/migration/**",
        )
        trimTrailingWhitespace()
        endWithNewline()
    }
    // Markdown keeps trailing spaces (two spaces are a line break). Only the final newline is enforced.
    format("markdown") {
        target("*.md", "**/*.md")
        targetExclude("**/build/**")
        endWithNewline()
    }
}

tasks.named("check") {
    dependsOn(tasks.named("spotlessCheck"))
}
