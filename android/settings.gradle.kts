// 安卓版单独成一个 Gradle 工程，与 PC 版（Go）完全隔离：
// 只有 internal/webui 的前端资产是共享的，由 app 模块的 syncWebuiAssets 任务拷进 assets。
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
        google()
        mavenCentral()
    }
}

rootProject.name = "Canyou"
include(":app")
