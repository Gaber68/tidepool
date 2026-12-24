plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "tidepool.player"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "tidepool.player"
        minSdk = 26
        targetSdk = 36
        versionCode = 6
        versionName = "1.4.2"
    }
    buildFeatures { compose = true }
    buildTypes {
        // shortcut: signed with this PC's debug key, fine for personal installs; a store release needs its own key.
        release {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.media3:media3-exoplayer:1.9.5")
    implementation("androidx.media3:media3-session:1.9.5")
    implementation("dev.chrisbanes.haze:haze-glass:2.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517") // the Android version is an empty stub in unit tests
}
