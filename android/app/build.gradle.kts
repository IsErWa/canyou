import org.gradle.api.tasks.Sync
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// ---- A5-1 版本注入 ----
// scripts/android_version.ps1 归一 PC 的 VER 后写 android/version.properties（不入库）：
//   versionName=1.0.1.0 / versionCode=1000001 / releaseVersion=v1.0.1
// 本地未生成该文件时回退到开发默认值 `dev`（与 PC 的 `cmd/canyou/main.go` 里 `var Version = "dev"`
// 同字：未盖版本的调试构建在密码页上同样显示 `dev`，避免卡上一个与真实版本无关的假号）。
val canyouVersionProps = Properties().apply {
    val f = rootProject.file("version.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val canyouVersionName = canyouVersionProps.getProperty("versionName") ?: "dev"
val canyouVersionCode = (canyouVersionProps.getProperty("versionCode") ?: "1").toInt()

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
    // K-71：对齐 PLAN §6 的 targetSdk 35。AGP 8.5.2 对 compileSdk 35 只报「未测到 35」的告警，
    // 构建与产物都不受影响；SDK 侧需要 platforms;android-35（check-android.ps1 会先确认）。
    compileSdk = 35

    defaultConfig {
        applicationId = "com.iserwa.canyou"
        // 29 起可以直接用 Environment.isExternalStorageManager()，与 PLAN §6.3 的权限分档一致
        minSdk = 29
        // targetSdk 35 会让 Android 15 强制 edge-to-edge，而本机只有 API 34 的 AVD 可验；
        // 窗口外观由 res/values*/themes.xml 的 windowOptOutEdgeToEdgeEnforcement 显式保持旧行为（K-71）。
        targetSdk = 35
        // A5-1：版本号由 scripts/android_version.ps1 归一后写 android/version.properties；
        // 文件不存在（未做发布构建）时回退到开发默认值，不影响本地 assembleDebug。
        versionCode = canyouVersionCode
        versionName = canyouVersionName
    }

    // A5-3：签名只认环境变量，keystore 不入库（见 PLAN §5 A5-3 与 android/.gitignore）。
    // 四个变量齐了才注册 release 签名，否则 release 构建保持未签名（CI 之外不会误签）。
    signingConfigs {
        val storePath = System.getenv("CANYOU_KEYSTORE")
        val storePass = System.getenv("CANYOU_KEYSTORE_PASSWORD")
        val alias = System.getenv("CANYOU_KEY_ALIAS")
        val keyPass = System.getenv("CANYOU_KEY_PASSWORD")
        if (!storePath.isNullOrEmpty() && !storePass.isNullOrEmpty() &&
            !alias.isNullOrEmpty() && !keyPass.isNullOrEmpty()
        ) {
            create("release") {
                storeFile = file(storePath)
                storePassword = storePass
                keyAlias = alias
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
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

    // assets 全是构建产物：源在 internal/webui，这里只挂目录，不在 app/src/main/assets 里维护副本。
    // 直接挂 TaskProvider（而不是它的 destinationDir）：Gradle 会把同步任务记成该目录的 builtBy，
    // 资源合并、lint 模型、打包等所有消费者都会自动依赖它。只挂目录、再逐个任务补 dependsOn
    // 会漏掉 lint 这类非固定集合的消费者（A5-1 的 release 构建就是这么失败的）。
    sourceSets.getByName("main").assets.srcDir(syncWebuiAssets)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    // A3-4 第 5 条：新标签页预览（PDF/HTML/文本）交给 Custom Tabs
    implementation(libs.androidx.browser)
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
}
