plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "pl.safegps.app"
    compileSdk = 35
    defaultConfig { applicationId = "pl.safegps.app"; minSdk = 26; targetSdk = 35; versionCode = 4; versionName = "0.2.2" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies { implementation("com.journeyapps:zxing-android-embedded:4.3.0") }
