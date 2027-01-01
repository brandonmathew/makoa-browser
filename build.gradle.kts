// Top-level build file. Plugin versions live in gradle/libs.versions.toml.
// AGP 9 has built-in Kotlin: org.jetbrains.kotlin.android is intentionally
// NOT applied anywhere (applying it fails the build on AGP 9).
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.roborazzi) apply false
    alias(libs.plugins.ksp) apply false
}
