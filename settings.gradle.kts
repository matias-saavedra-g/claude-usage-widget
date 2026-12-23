pluginManagement {
    repositories {
        google()
        // Google's mirror of Maven Central, which rate-limits CI runners (HTTP 429). It must come
        // first: Gradle stops at a 429 instead of trying the next repository.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/") // see above
        mavenCentral()
    }
}

rootProject.name = "ClaudeUsageWidget"
include(":app")
