import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The release APK is built here unsigned, so no signing key is needed or looked
// for. The key's owner signs that file outside this repository. An unsigned APK
// does not install, and the debug key is never used for a release.

// The Bitcoin Core daemon this app runs, unmodified: PocketCore's build of 32.1.
// Its hash is pinned here. A build with another file fails, and the app compares
// the file it is about to run with the same value.
val bitcoind = file("src/main/jniLibs/arm64-v8a/libbitcoind.so")
val pinnedBitcoindSha256 = "6becfe26657d216dc84161f9f9c0e4beb6f76634ed6f74d1a8330719a8c74f02"
val bitcoindSha256 = MessageDigest.getInstance("SHA-256").digest(bitcoind.readBytes())
    .joinToString("") { "%02x".format(it) }
require(bitcoindSha256 == pinnedBitcoindSha256) {
    "$bitcoind has SHA-256 $bitcoindSha256, not the pinned $pinnedBitcoindSha256"
}

android {
    namespace = "com.corejbh.pocketcorelite"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.corejbh.pocketcorelite"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        buildConfigField("String", "BITCOIND_SHA256", "\"$bitcoindSha256\"")
        ndk {
            // The daemon is one aarch64 program.
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake { targets += "archivekeys" }
        }
        versionName = "0.2.1-prototype"
    }

    buildTypes {
        debug {
            // No minification on debug: crash traces from a prototype stay readable.
            isMinifyEnabled = false
        }
        release {
            // Not debuggable. The code is not shrunk, so what ships is what the
            // tests ran on.
            isMinifyEnabled = false
            signingConfig = null
        }
    }

    // libsecp256k1 as it is in Bitcoin Core, for the archive's public keys.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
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
        // android.util.Log does nothing in a unit test.
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        jniLibs {
            // Android runs a program only from the folder where it unpacked the app's libraries.
            useLegacyPackaging = true
            // Shipped byte for byte, or its hash would be another one.
            keepDebugSymbols += "**/libbitcoind.so"
        }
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
    testImplementation("org.json:json:20240303")
}
