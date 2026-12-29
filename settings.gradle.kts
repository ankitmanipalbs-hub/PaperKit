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
        maven {
            url = uri("https://jitpack.io")
            content {
                includeGroupByRegex("cz\\.adaptech.*")
                includeGroupByRegex("com\\.github\\.adaptech-cz.*")
            }
        }
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "PaperKit"

include(
    ":app",
    ":core:common",
    ":core:designsystem",
    ":core:imaging",
    ":core:ocr",
    ":core:pdf",
    ":feature:scanner",
    ":feature:passport",
    ":feature:pdfcompress",
    ":feature:pdfeditor",
    ":feature:phototools",
)
