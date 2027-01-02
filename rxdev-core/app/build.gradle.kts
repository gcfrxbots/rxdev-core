plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.keepebble.companion"
    compileSdk {
        version = release(37) {
            minorApiLevel = 0
        }
    }

    defaultConfig {
        applicationId = "com.keepebble.companion"
        minSdk = 26
        targetSdk = 36
        versionCode = 75
        versionName = "2.7.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        val ksPath = listOfNotNull(
            System.getenv("RXDEV_STORE_FILE"),
            providers.gradleProperty("RXDEV_STORE_FILE").orNull,
        ).firstOrNull { it.isNotBlank() && file(it).exists() }
        if (ksPath != null) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("RXDEV_STORE_PASSWORD")
                    ?: providers.gradleProperty("RXDEV_STORE_PASSWORD").orNull
                keyAlias = System.getenv("RXDEV_KEY_ALIAS")
                    ?: providers.gradleProperty("RXDEV_KEY_ALIAS").orNull
                keyPassword = System.getenv("RXDEV_KEY_PASSWORD")
                    ?: providers.gradleProperty("RXDEV_KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

tasks.matching { it.name == "validateSigningRelease" || it.name == "packageRelease" }.configureEach {
    doFirst {
        require(android.signingConfigs.findByName("release") != null) {
            "Release keystore not configured. Set RXDEV_STORE_FILE, RXDEV_STORE_PASSWORD, RXDEV_KEY_ALIAS, and RXDEV_KEY_PASSWORD in ~/.gradle/gradle.properties or environment variables."
        }
    }
}

dependencies {
    implementation(project(":keep-core"))

    // PebbleKit Android 2 (Core Devices / Rebble libpebble3)
    implementation("io.rebble.pebblekit2:client:1.3.2")

    // Jetpack Compose + Material 3
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")

    // AndroidX core, lifecycle, work, secure storage
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    // Coroutines & Serialization
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
