plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// The phone app has the same version as desktop UDM (read from app.py), so one GitHub release covers all.
val udmVersion: String = Regex("""APP_VERSION\s*=\s*"([^"]+)"""")
    .find(rootProject.file("../app.py").readText())?.groupValues?.get(1) ?: "0.0.0"
val udmVersionCode: Int = Regex("""(\d+)\.(\d+)\.(\d+)""").find(udmVersion)!!.destructured.let { (a, b, c) ->
    a.toInt() * 1_000_000 + b.toInt() * 10_000 + c.toInt() * 100 + (if (udmVersion.contains("-")) 0 else 50)
}

android {
    namespace = "com.pixelmonklab.udm"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pixelmonklab.udm"
        minSdk = 26
        targetSdk = 35
        versionCode = udmVersionCode
        versionName = udmVersion
    }

    signingConfigs {
        // A fixed key keeps updates installable over older versions (set UDM_KEYSTORE* in CI for releases)
        create("udm") {
            val ks = System.getenv("UDM_KEYSTORE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storeType = "pkcs12"
                storePassword = System.getenv("UDM_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("UDM_KEY_ALIAS")
                keyPassword = System.getenv("UDM_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (System.getenv("UDM_KEYSTORE") != null) signingConfigs.getByName("udm")
                            else signingConfigs.getByName("debug")
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    packaging {
        jniLibs { useLegacyPackaging = true }      // yt-dlp's Python and FFmpeg must be extracted to disk
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
}

dependencies {
    val ytdl = "0.18.1"
    implementation("io.github.junkfood02.youtubedl-android:library:$ytdl")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:$ytdl")

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("io.coil-kt:coil-compose:2.7.0")
}
