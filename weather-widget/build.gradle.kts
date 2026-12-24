// Versions checked December 2026 (latest stable releases).
// AGP 9 compiles Kotlin itself, so the org.jetbrains.kotlin.android plugin isn't used.
plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}
