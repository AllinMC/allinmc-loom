import org.gradle.api.initialization.resolve.RepositoriesMode

pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    // 注册 JDK 工具链下载仓库，供本机开发在缺少所需 JDK 时自动补给。
    // 该解析器只在本地自动检测找不到匹配 JDK 且 auto-download 开启时才联网下载；
    // CI 显式预装 JDK 并禁用 auto-download，故在 CI 永不触发，仅为开发便利兜底。
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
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
