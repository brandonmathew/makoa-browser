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
        // GeckoView stable channel (Mozilla Maven).
        maven(url = "https://maven.mozilla.org/maven2/")
    }
}

rootProject.name = "makoa-browser"
include(":app")
