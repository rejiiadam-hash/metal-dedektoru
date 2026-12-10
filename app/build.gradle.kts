plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Güncelleme kaynağı: GitHub deposu (herkese açık olmalı)
val githubRepo = (project.findProperty("githubRepo") as String?) ?: "rejiiadam-hash/metal-dedektoru"
// CI her derlemede artan numara verir; yerelde 1
val buildNumber = (System.getenv("BUILD_NUMBER") ?: "1").toInt()

android {
    namespace = "com.ilkim.metaldedektor"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ilkim.metaldedektor"
        minSdk = 24
        targetSdk = 35
        versionCode = buildNumber
        versionName = "1.$buildNumber"
        buildConfigField("String", "GITHUB_REPO", "\"$githubRepo\"")
    }

    // İmza anahtarı depoda DEĞİL: CI, GitHub Secrets'tan (KEYSTORE_BASE64, KEYSTORE_PASSWORD)
    // app/release.jks dosyasını oluşturur. Güncellemelerin üstüne kurulabilmesi için
    // her sürüm aynı anahtarla imzalanır.
    val keystorePassword = System.getenv("KEYSTORE_PASSWORD")
    val keystoreFile = file("release.jks")
    val hasKeystore = keystorePassword != null && keystoreFile.exists()

    signingConfigs {
        if (hasKeystore) {
            create("release") {
                storeFile = keystoreFile
                storePassword = keystorePassword
                keyAlias = "metal"
                keyPassword = keystorePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasKeystore) signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
}
