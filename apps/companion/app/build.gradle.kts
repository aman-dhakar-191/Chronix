plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.noctan.chronix"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.noctan.chronix"
        minSdk = 26
        targetSdk = 35
        // Injected by the Release workflow (-PappVersionName / -PappVersionCode)
        // so the APK reports the released version; the store reads this to detect updates.
        versionCode = (project.findProperty("appVersionCode") as String?)?.toInt() ?: 1
        versionName = (project.findProperty("appVersionName") as String?) ?: "0.1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    // Agent Bridge: lets AI agents reach the watch through Aman's Agent Tools SDK.
    implementation("aman-dhakar-191:agent-tools-sdk:0.15.0@aar")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
