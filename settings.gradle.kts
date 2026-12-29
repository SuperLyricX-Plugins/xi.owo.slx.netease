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
        mavenLocal()
        google()
        mavenCentral()
        maven("https://api.xposed.info/")
        maven("https://jitpack.io") {
            content {
                includeGroupByRegex("com\\.github\\.HChenX.*")
            }
        }
    }
}

rootProject.name = "SuperLyricX-Plugin-Template"
