import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val ksProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.sharehub"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.sharehub"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }
    signingConfigs {
        create("release") {
            // القيم من keystore.properties محلياً، أو من متغيرات البيئة في CI
            storeFile = rootProject.file(System.getenv("KEYSTORE_PATH") ?: ksProps.getProperty("storeFile", "sharehub-release.jks"))
            storePassword = System.getenv("KEYSTORE_PASSWORD") ?: ksProps.getProperty("storePassword")
            keyAlias = System.getenv("KEY_ALIAS") ?: ksProps.getProperty("keyAlias", "sharehub")
            keyPassword = System.getenv("KEY_PASSWORD") ?: ksProps.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.google.android.gms:play-services-nearby:19.3.0")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
}
