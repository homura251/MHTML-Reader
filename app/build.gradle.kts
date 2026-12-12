plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.example.mhtmllens"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.example.mhtmllens"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.1"
    }

    val releaseKeystore = System.getenv("MHTML_SIGNING_KEYSTORE")?.takeIf { it.isNotBlank() }
    if (releaseKeystore != null) {
        signingConfigs {
            create("preRelease") {
                storeFile = file(releaseKeystore)
                storePassword = requireNotNull(System.getenv("MHTML_SIGNING_STORE_PASSWORD"))
                keyAlias = requireNotNull(System.getenv("MHTML_SIGNING_KEY_ALIAS"))
                keyPassword = requireNotNull(System.getenv("MHTML_SIGNING_KEY_PASSWORD"))
            }
        }
    }

    buildTypes {
        release {
            // AGP 9.3+: R8 full mode, code and resource optimization.
            optimization {
                enable = true
            }
            // Installable pre-release; persistent private key optional.
            signingConfig = signingConfigs.getByName(if (releaseKeystore != null) "preRelease" else "debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("androidx.webkit:webkit:1.16.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
}
