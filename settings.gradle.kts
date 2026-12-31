pluginManagement {
    repositories {
        google()
        // Mirror of Maven Central, which refuses CI runners that download too much.
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        // Mirror of Maven Central, which refuses CI runners that download too much.
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
    }
}
rootProject.name = "gotchi-dock"
include(":app")
