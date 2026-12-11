plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.jpeg91.blota"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.jpeg91.blota"
        minSdk = 21
        targetSdk = 34
        versionCode = 8
        versionName = "0.8"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
