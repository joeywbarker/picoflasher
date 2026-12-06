// Pico Pin Tester: a separate app from Pico Flasher, built with the same Gradle wrapper:
//   ../gradlew -p pintester assembleRelease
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
    }
}
rootProject.name = "PicoPinTester"
include(":app")
