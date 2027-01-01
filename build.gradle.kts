// PocketCore Archive is a prototype. It is built against the same platform level
// as PocketCore (API 36, AGP 8.11.1, Gradle 8.13) so a screen compares like for
// like, but it ships no daemon and no release configuration: releases and the
// signing key are handled outside this repository.
plugins {
    id("com.android.application") version "8.11.1" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
}
