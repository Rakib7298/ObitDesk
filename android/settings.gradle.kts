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
    }
}

rootProject.name = "OrbitDesk"

include(":app")
include(":core:common")
include(":core:database")
include(":core:design")
include(":core:rustbridge")
include(":core:security")
include(":platform:biometrics")
include(":platform:webview")
include(":feature:providers")
include(":feature:execution")
include(":feature:collaboration")
include(":feature:files")
include(":feature:meetings")
