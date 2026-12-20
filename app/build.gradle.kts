import java.util.Properties

// Sandi keystore dibaca dari ~/kunci/kilatdown.keystore.txt (KEYSTORE=, ALIAS=, SANDI=).
// TIDAK ada rahasia di repo: tanpa berkas itu, build release tetap jalan tapi tak bertanda tangan.
val kunci = Properties().apply {
    val f = File(System.getProperty("user.home"), "kunci/kilatdown.keystore.txt")
    if (f.exists()) f.inputStream().use { load(it) }
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kilatdown"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.seaghostcreative.kilatdown"
        minSdk = 33   // syarat NewPipeExtractor tanpa desugaring (README v0.27)
        targetSdk = 34
        versionCode = 10
        versionName = "0.6.4"
        // Versi GitHub memeriksa pembaruan sendiri; versi Play wajib false (kebijakan Play).
        buildConfigField("boolean", "UPDATE_CHECK", "true")
    }

    buildFeatures { buildConfig = true }

    signingConfigs {
        create("rilis") {
            val ks = kunci.getProperty("KEYSTORE")
            if (ks != null) {
                storeFile = file(ks.replaceFirst("~", System.getProperty("user.home")))
                storePassword = kunci.getProperty("SANDI")
                keyAlias = kunci.getProperty("ALIAS")
                keyPassword = kunci.getProperty("SANDI")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (kunci.getProperty("KEYSTORE") != null) signingConfig = signingConfigs.getByName("rilis")
        }
        debug {
            applicationIdSuffix = ".debug"   // bisa terpasang berdampingan dengan versi rilis
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    // GPL-3.0-or-later (TeamNewPipe e.V.) — used unmodified via JitPack artifact
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.2")
}
