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
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Mogs"

// App shell: navigation, DI, theming (spec 2.2)
include(":app")

// Core (no UI, no Android framework above page storage)
include(":core:model")
include(":core:imaging")
include(":core:pdfwriter")
include(":core:pdftools")

// Data and monetisation
include(":data")
include(":ads")

// Features
include(":feature:camera")
include(":feature:editor")
include(":feature:pages")
include(":feature:export")
include(":feature:pdftools")
