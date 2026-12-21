// Modul core: mesin unduh KilatDown murni JVM, dipakai aplikasi Android (:app) dan desktop (:desktop).
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // GPL-3.0-or-later (TeamNewPipe e.V.) — used unmodified via JitPack artifact
    api("com.github.TeamNewPipe:NewPipeExtractor:v0.27.2")
    // org.json sudah ada di Android; desktop menambahkannya sendiri.
    compileOnly("org.json:json:20261213")
    testImplementation(kotlin("test"))
    testImplementation("org.json:json:20261213")
}

tasks.test {
    useJUnitPlatform()
    // sama dengan desktop (Main.kt): JDK tak membuang header Sec-Fetch-Mode (Instagram)
    systemProperty("sun.net.http.allowRestrictedHeaders", "true")
}
