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

rootProject.name = "My Secrets"
include(":app")
include(":auth:domain")
include(":auth:data")
include(":core:ui")
include(":common")
include(":store:core")
include(":store:api")
includeBuild("build-logic")
include(":analytics:api")
include(":analytics:core")
include(":backup:api")
include(":backup:core")
include(":crypto:core")
