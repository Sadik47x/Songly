pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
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
    }
}

rootProject.name = "Songly"

include(
    ":app",
    ":core:model",
    ":core:network",
    ":core:database",
    ":core:ui",
    ":source:api",
    ":source:local",
    ":source:innertube",
    ":source:extra",
    ":lyrics",
    ":playback"
)
