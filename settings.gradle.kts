pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
        maven { url = uri("https://maven.pkg.jetbrains.space/public/p/compose/dev") }
    }
}
rootProject.name = "KilatDown"
include(":core", ":desktop")
// CI desktop (-PhanyaDesktop) tak punya Android SDK: lewati modul :app
if (providers.gradleProperty("hanyaDesktop").orNull == null) include(":app")
