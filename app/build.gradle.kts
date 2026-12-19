// CodRadar — app/build.gradle.kts
// Zero third-party runtime dependencies: Android framework SDK + Kotlin stdlib + NDK (C).
// Native capture core: app/src/main/cpp (zdtun-based packet loop, see NOTICE).

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.aksell.codradar"
    compileSdk = 34
    // CI may pass -Pcodradar.ndk=<installed version>; default is AGP 8.5's NDK.
    ndkVersion = (project.findProperty("codradar.ndk") as String?) ?: "26.3.11579264"

    defaultConfig {
        applicationId = "com.aksell.codradar"
        minSdk = 26          // Ali's Galaxy A52s runs Android 13/14; 26 keeps java.time & NotificationChannel
        targetSdk = 34
        versionCode = 4
        versionName = "0.1.3"

        ndk {
            // -Pcodradar.x86 builds an x86_64-only APK for CI emulator screenshots
            abiFilters += if (project.hasProperty("codradar.x86")) listOf("x86_64") else listOf("arm64-v8a", "armeabi-v7a")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=none")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // Committed debug keystore (standard "android" passwords) so every debug build
    // is signed with the same key and installs over the previous one.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    // -Pcodradar.shots adds a CI-only widget preview host (src/shots) to the debug build; never set for the delivered APK.
    if (project.hasProperty("codradar.shots")) {
        sourceSets.getByName("debug") {
            java.srcDir("src/shots/java")
            manifest.srcFile("src/shots/AndroidManifest.xml")
        }
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }
}

dependencies {
    // Test-only: JUnit4 for the JVM unit tests in src/test.
    testImplementation("junit:junit:4.13.2")
}
