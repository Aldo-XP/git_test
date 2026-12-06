import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// keystore/keystore.properties and secrets.properties live only on this machine (gitignored).
// secrets.properties holds the house address + invite key so the app works out of the box;
// build-and-ship.sh writes it from ~/.hearth/config.json.
fun props(name: String): Properties = Properties().apply {
    val f = rootProject.file(name)
    if (f.exists()) f.inputStream().use { load(it) }
}
val ks = props("keystore/keystore.properties")
val secrets = props("secrets.properties")

android {
    namespace = "com.aldo.hearth"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.aldo.hearth"
        minSdk = 29
        targetSdk = 35
        versionCode = 7
        versionName = "1.4.0"
        buildConfigField("String", "DEFAULT_BASE_URL", "\"${secrets.getProperty("baseUrl", "https://mac-mini.tailae7c59.ts.net:8443")}\"")
        buildConfigField("String", "DEFAULT_KEY", "\"${secrets.getProperty("key", "")}\"")
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file(ks.getProperty("storeFile", "keystore/hearth-release.jks"))
            storePassword = ks.getProperty("storePassword", "")
            keyAlias = ks.getProperty("keyAlias", "hearth")
            keyPassword = ks.getProperty("keyPassword", "")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
