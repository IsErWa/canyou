// 安卓版单独成一个 Gradle 工程，与 PC 版（Go）完全隔离：
// 只有 internal/webui 的前端资产是共享的，由 app 模块的 syncWebuiAssets 任务拷进 assets。
//
// 镜像（K-53）：部分网络下 repo.maven.apache.org 只有百来 KB/s 且中途断流，Gradle 会卡在
// 60 MB 级的 kotlin-compiler-embeddable 上直到超时。这里给两个**可选**环境变量，不设置时
// 与默认仓库行为完全一致：
//   CANYOU_MAVEN_MIRROR   —— Maven Central 镜像，如 https://maven.aliyun.com/repository/public
//   CANYOU_GOOGLE_MIRROR  —— Google Maven 镜像，如 https://maven.aliyun.com/repository/google
// 镜像只加在最前面，默认仓库仍然保留，镜像缺某个坐标时会自然回落到官方仓库。
pluginManagement {
    repositories {
        System.getenv("CANYOU_GOOGLE_MIRROR")?.takeIf { it.isNotBlank() }?.let { maven(it) }
        System.getenv("CANYOU_MAVEN_MIRROR")?.takeIf { it.isNotBlank() }?.let { maven(it) }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        System.getenv("CANYOU_GOOGLE_MIRROR")?.takeIf { it.isNotBlank() }?.let { maven(it) }
        System.getenv("CANYOU_MAVEN_MIRROR")?.takeIf { it.isNotBlank() }?.let { maven(it) }
        google()
        mavenCentral()
    }
}

rootProject.name = "Canyou"
include(":app")
