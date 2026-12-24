// The Android app: a build of its own, so that the rest builds without an
// Android SDK. It takes the modules it needs from the main build next to it.

pluginManagement {
    repositories {
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "tegami-android"

includeBuild("..")
include("app")
