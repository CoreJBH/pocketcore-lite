plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Prototype scope: there is no daemon to bundle and no release signing here.
// A release build starts work those two owners (the daemon build and the signing
// key) have not agreed to yet, so the build says so instead of producing an
// artifact that looks shippable.
if (gradle.startParameter.taskNames.any { it.lowercase().contains("release") }) {
    throw GradleException(
        "PocketCore Archive is a prototype: release builds and the signing key are " +
            "handled outside this repository. Build debug and unit tests only."
    )
}

android {
    namespace = "com.corejbh.pocketcorelite"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.corejbh.pocketcorelite"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.2-prototype"
    }

    buildTypes {
        debug {
            // No minification on debug: crash traces from a prototype stay readable.
            isMinifyEnabled = false
            applicationIdSuffix = ".test"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        // The About card prints the version the build really has.
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = false
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/LICENSE.md",
                "META-INF/LICENSE-notice.md"
            )
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Google's permission for the owner's Drive. Nothing else in the app uses it.
    implementation("com.google.android.gms:play-services-auth:22.0.0")

    testImplementation("junit:junit:4.13.2")
}
