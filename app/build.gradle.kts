plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.evpmedia.android"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.evpmedia.android"
        minSdk = 26
        targetSdk = 34
        versionCode = 6
        versionName = "0.04.1"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") } // 64-bit + 32-bit phones
    splits { abi { isEnable = true; reset(); include("arm64-v8a", "armeabi-v7a"); isUniversalApk = true } }
    }
    buildTypes {
        // Debug APK must be debuggable (Revyl warns otherwise); release stays non-debuggable.
        debug { isDebuggable = true }
        release { isMinifyEnabled = false; isDebuggable = false }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}
dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")
    implementation("org.videolan.android:libvlc-all:3.6.5") // VLC engine (LGPL-2.1)
}
