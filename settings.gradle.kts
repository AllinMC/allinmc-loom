import org.gradle.api.initialization.resolve.RepositoriesMode

pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven {
            url = uri("https://maven.fabricmc.net/")
            content {
                includeGroup("net.fabricmc")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "allinmc-loom"

include("api-model", "engine", "gradle-plugin", "integration-tests")
