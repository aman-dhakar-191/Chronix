plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.noctan.titanwatch"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.noctan.titanwatch"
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
}
