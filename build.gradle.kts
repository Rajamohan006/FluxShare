// Top-level build file — plugin declarations only.
// The SonarQube plugin is applied + configured in app/build.gradle.kts where it has
// access to the Android extension (source dirs, coverage paths, etc.).
// All versions are managed via gradle/libs.versions.toml.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android)       apply false
    alias(libs.plugins.kotlin.compose)       apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.hilt.android)         apply false
    alias(libs.plugins.ksp)                  apply false
    alias(libs.plugins.sonarqube)            apply false
}

tasks.register("clean", Delete::class) {
    delete(layout.buildDirectory)
}