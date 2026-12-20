plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kilatdown"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.kilatdown"
        minSdk = 33   // syarat NewPipeExtractor tanpa desugaring (README v0.27)
        targetSdk = 34
        versionCode = 7
        versionName = "0.6.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
