import java.text.SimpleDateFormat
import java.util.Date

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 默认的多人会议转写服务地址；自建或换环境：./gradlew assembleRelease -Pmeeting.STREAM_URL=wss://…
val environment = providers.gradleProperty("meeting.ENV").orElse("production").get()
val host = when (environment) {
    "preview" -> "solution.preview.fourhz.cn"
    "test" -> "solution.test.fourhz.cn"
    "production" -> "solution.fourhz.cn"
    else -> error("meeting.ENV 必须为 preview、test 或 production")
}
val streamUrl = providers.gradleProperty("meeting.STREAM_URL")
    .orElse("wss://$host/v1/multi-speaker-separation/realtime").get()
// 海外服务（fourhz.ai）只有正式环境；预览、测试或指定了 STREAM_URL 的构建不提供「海外」地区
val globalStreamUrl = if (environment == "production" && !providers.gradleProperty("meeting.STREAM_URL").isPresent)
    "wss://solution.fourhz.ai/v1/multi-speaker-separation/realtime" else ""

// 录音背贴（设备管理）：可选功能，默认关闭；关闭时界面不出现设备入口，也不申请蓝牙权限。-Pmeeting.DEVICES=true 打开
val devices = providers.gradleProperty("meeting.DEVICES").orElse("false").get().toBoolean()

// 版本标识：代码提交号（-Pmeeting.GIT_SHA 优先，否则读 git，取不到写 dev）和构建时间，显示在「设置 → 关于」，反馈问题时附上
val gitSha = (findProperty("meeting.GIT_SHA") as String?) ?: runCatching {
    providers.exec { commandLine("git", "rev-parse", "--short", "HEAD"); isIgnoreExitValue = true }.standardOutput.asText.get().trim()
}.getOrNull()?.takeIf { it.isNotEmpty() } ?: "dev"
val buildTime = SimpleDateFormat("yyyy-MM-dd HH:mm").format(Date())

// 与网页版共用设备页，蓝牙交互由 Android 提供。
val appAssetsDir = layout.buildDirectory.dir("generated/appAssets")
val copyAppAssets = tasks.register<Copy>("copyAppAssets") {
    from(rootProject.file("../CHANGELOG.md"))
    from(rootProject.file("../CHANGELOG.en.md"))
    from(rootProject.file("../web/device")) {
        include("device-page.js", "device-page.css", "native.html")
        into("device")
    }
    into(appAssetsDir)
}
tasks.named("preBuild") { dependsOn(copyAppAssets) }

android {
    namespace = "ai.fourhz.meeting"
    // App 内切换语言：打包成 AAB 时不按语言拆分，所有语言资源都在包里
    bundle { language { enableSplit = false } }
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "ai.fourhz.meeting"
        minSdk = 26
        targetSdk = 36
        versionCode = 21
        versionName = "0.6.0"
        buildConfigField("String", "DEFAULT_STREAM_URL", "\"$streamUrl\"")
        buildConfigField("String", "GLOBAL_STREAM_URL", "\"$globalStreamUrl\"")
        buildConfigField("boolean", "DEVICES", "$devices")
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
    }
    buildFeatures { compose = true; buildConfig = true }
    sourceSets["main"].assets.srcDir(appAssetsDir)
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // 正式签名：在 ~/.gradle/gradle.properties 或命令行提供 meeting.KEYSTORE / meeting.KEYSTORE_PASSWORD / meeting.KEY_ALIAS / meeting.KEY_PASSWORD；
    // 没提供时 release 用调试证书签名，只适合自测。
    val keystore = findProperty("meeting.KEYSTORE") as String?
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore)
            storePassword = findProperty("meeting.KEYSTORE_PASSWORD") as String?
            keyAlias = findProperty("meeting.KEY_ALIAS") as String?
            keyPassword = findProperty("meeting.KEY_PASSWORD") as String?
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (keystore != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
