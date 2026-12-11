plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.swipebersih.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.swipebersih.app"
        minSdk = 30
        targetSdk = 35
        // Naik otomatis di GitHub Actions (nomor run), supaya APK baru selalu bisa menimpa yang lama
        versionCode = maxOf(5, System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 5)
        versionName = "2.0"
    }
    // Kunci tanda tangan TETAP, hanya dari environment (GitHub Secrets). Kunci TIDAK ada di repo.
    // Tanpa environment itu (build lokal, fork orang lain) dipakai kunci debug bawaan Android.
    val pilahKeystore = System.getenv("PILAH_KEYSTORE")
    signingConfigs {
        if (pilahKeystore != null) {
            create("pilah") {
                storeFile = file(pilahKeystore)
                storePassword = System.getenv("PILAH_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("PILAH_KEY_ALIAS")
                keyPassword = System.getenv("PILAH_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        // Workflow GitHub menjalankan assembleDebug, jadi tipe "debug" dibuat teroptimasi (R8, tidak debuggable).
        // Hasilnya tetap app-debug.apk di lokasi yang sama, tanpa perlu mengubah file workflow.
        debug {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("pilah") ?: signingConfigs.getByName("debug")
        }
        release {
            // R8: buang kode yang tidak terpakai + optimasi, jauh lebih cepat dari build debug
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("pilah") ?: signingConfigs.getByName("debug")
        }
    }
    lint { checkReleaseBuilds = false }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-video:2.7.0")
    // Memasang baseline profile (src/main/baseline-prof.txt) saat app diinstal: kode Compose sudah terkompilasi di start pertama
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
}
