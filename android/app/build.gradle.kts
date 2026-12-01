import org.gradle.api.tasks.Sync

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// ---- 前端资产同步（A1-2） ----
// internal/webui 是两端唯一共享资产：安卓侧不维护第二份拷贝，构建期拷进 assets/webui/**。
// 只 add 不 delete：源目录零改动，Gradle 的 Sync 会清掉上次多余的文件，避免改名后残留旧资源。
val webuiSource = rootProject.layout.projectDirectory.dir("../internal/webui")
val webuiAssetsDir = layout.buildDirectory.dir("generated/webuiAssets")

val syncWebuiAssets = tasks.register<Sync>("syncWebuiAssets") {
    group = "build"
    description = "把 internal/webui 的 templates/styles/scripts 同步进 APK assets"
    from(webuiSource.dir("templates")) { into("webui/templates") }
    from(webuiSource.dir("styles")) { into("webui/styles") }
    from(webuiSource.dir("scripts")) { into("webui/scripts") }
    // A3-1：/favicon.ico 由 ShareServer 直接吐字节，PC 那份由 go:embed 打进 exe，这里拷进 assets
    from(rootProject.layout.projectDirectory.file("../internal/assets/favicon-128x128.ico")) {
        into("webui")
        rename { "favicon.ico" }
    }
    into(webuiAssetsDir)
}

android {
    namespace = "com.iserwa.canyou"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.iserwa.canyou"
        // 29 起可以直接用 Environment.isExternalStorageManager()，与 PLAN §6.3 的权限分档一致
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = true
    }

    // assets 全是构建产物：源在 internal/webui，这里只挂目录，不在 app/src/main/assets 里维护副本
    sourceSets.getByName("main").assets.srcDir(syncWebuiAssets.map { it.destinationDir })
}

// 让资源合并任务显式依赖同步任务，不依赖 Provider 的隐式依赖推断
tasks.withType<com.android.build.gradle.tasks.MergeSourceSetFolders>().configureEach {
    dependsOn(syncWebuiAssets)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    // A3-4 第 5 条：新标签页预览（PDF/HTML/文本）交给 Custom Tabs
    implementation(libs.androidx.browser)
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
}
