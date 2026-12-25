// KilatDown untuk Windows & Linux: Compose Multiplatform Desktop di atas mesin :core yang sama dengan Android.
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

// Versi desktop terpisah dari versionName Android; tag rilisnya "desktop-vX.Y.Z".
val versiDesktop = "0.9.2"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.json:json:20261213")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
}

// Versi dibaca app saat jalan (layar Tentang & cek pembaruan).
val tulisVersi by tasks.registering {
    val out = layout.buildDirectory.dir("generated/versi")
    outputs.dir(out)
    doLast {
        val f = out.get().file("kilatdown-versi.txt").asFile
        f.parentFile.mkdirs(); f.writeText(versiDesktop)
    }
}
// Ekstensi browser (folder ekstensi/ di akar repo) ikut dibundel sebagai satu zip;
// app mengekstraknya ke folder data supaya bisa dipasang lewat "Load unpacked".
val bundelEkstensi by tasks.registering(Zip::class) {
    from(rootProject.file("ekstensi")) { exclude("README.md") }
    archiveFileName.set("kilatdown-ekstensi.zip")
    destinationDirectory.set(layout.buildDirectory.dir("generated/ekstensi"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
sourceSets.main {
    resources.srcDir(tulisVersi)
    resources.srcDir(bundelEkstensi.map { it.destinationDirectory })
}

compose.desktop {
    application {
        mainClass = "com.kilatdown.desktop.MainKt"
        jvmArgs += listOf("-Xmx512m", "-Dfile.encoding=UTF-8")

        buildTypes.release.proguard { isEnabled.set(false) } // NewPipe/Rhino banyak refleksi

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Deb)
            packageName = "KilatDown"
            packageVersion = versiDesktop
            description = "Pengunduh cepat multi-koneksi"
            vendor = "Seaghost Creative"
            copyright = "© 2026 Seaghost Creative. GPL-3.0-or-later + syarat tambahan (NOTICE)."
            licenseFile.set(rootProject.file("LICENSE"))
            // Modul yang dibutuhkan NewPipe/Rhino & TLS, plus jdk.httpserver untuk jembatan ekstensi browser:
            modules("java.naming", "java.net.http", "java.scripting", "jdk.crypto.ec", "java.sql", "jdk.unsupported", "jdk.httpserver")

            windows {
                iconFile.set(project.file("ikon/kilatdown.ico"))
                menuGroup = "KilatDown"
                shortcut = true
                menu = true
                dirChooser = true
                perUserInstall = true
                // JANGAN diganti: Windows memakai ini untuk mengenali versi lama saat memperbarui.
                upgradeUuid = "6f1d3c2a-8b47-4e8e-9a51-6b3f0c9d2e71"
            }
            linux {
                iconFile.set(project.file("ikon/kilatdown-512.png"))
                packageName = "kilatdown"
                debMaintainer = "seaghost80@users.noreply.github.com"
                menuGroup = "Network"
                shortcut = true
                appCategory = "net"
            }
        }
    }
}
