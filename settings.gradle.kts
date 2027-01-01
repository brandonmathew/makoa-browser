pluginManagement {
    repositories {
        google()
        // Google-hosted Maven Central mirror first: repo.maven.apache.org
        // returned HTTP 429 in CI for Robolectric artifacts (2027-01-01).
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
        // GeckoView stable channel (Mozilla Maven).
        maven(url = "https://maven.mozilla.org/maven2/")
    }
}

rootProject.name = "makoa-browser"
include(":app")
