plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.lockcal.agenda"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.lockcal.agenda"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "2.0"
    }
    // Fixed signing key so the Google OAuth SHA-1 stays the same on every build
    signingConfigs {
        getByName("debug") {
            storeFile = file("lockcal.keystore")
            storePassword = "lockcal123"
            keyAlias = "lockcal"
            keyPassword = "lockcal123"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.google.android.gms:play-services-auth:21.2.0")
}
