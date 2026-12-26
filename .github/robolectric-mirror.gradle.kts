// For CI only (see ci.yml): Robolectric from Google's mirror of Maven Central, everything
// else from where the build says.
val mirror = "https://maven-central.storage-download.googleapis.com/maven2/"

settingsEvaluated {
    dependencyResolutionManagement {
        repositories {
            exclusiveContent {
                forRepository { maven(mirror) { name = "robolectricMirror" } }
                filter { includeGroup("org.robolectric") }
            }
        }
    }
}

// the Android versions that Robolectric fetches by itself while the tests run
allprojects {
    tasks.withType<Test>().configureEach {
        systemProperty("robolectric.dependency.repo.url", mirror)
        systemProperty("robolectric.dependency.repo.id", "robolectricMirror")
    }
}
