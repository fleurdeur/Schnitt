// Standalone KMP build - deliberately NOT included from the root settings.gradle.kts.
// The Android app (:app -> android/) stays completely untouched: this build
// only runs when invoked with `cd kmp && ./gradlew ...` from a Mac (iOS) or
// anywhere (Android target). See docs/KMP.md.

pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "schnitt-kmp"
include(":shared")
