import java.text.SimpleDateFormat
import java.util.Date
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 上架版只连接海外。联调使用独立应用 ID，隔离登录、密钥和声纹。
val environment = providers.gradleProperty("meeting.ENV").orElse("production").get()
val domain = when (environment) {
    "test" -> "test.fourhz.cn"
    "production" -> "fourhz.ai"
    else -> error("meeting.ENV 必须为 test 或 production")
}
val globalStreamUrl = "wss://solution.$domain/v1/multi-speaker-separation/realtime"
val devices = false

// 与 iOS 共用默认主题色，命令行属性只覆盖本次构建。
val themeFile = rootProject.layout.projectDirectory.file("../Theme.xcconfig")
val brandRgb = providers.gradleProperty("TIRO_BRAND_RGB").orElse(
    providers.fileContents(themeFile).asText.map { text ->
        Properties().apply { load(text.reader()) }.getProperty("TIRO_BRAND_RGB").orEmpty()
    }
).get().trim()
require(brandRgb.matches(Regex("[0-9a-fA-F]{6}"))) { "TIRO_BRAND_RGB 应为六位 RGB" }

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
        versionCode = 33
        versionName = "0.7.0"
        if (environment == "test") applicationIdSuffix = ".cntest"
        buildConfigField("String", "MEETING_DOMAIN", "\"$domain\"")
        buildConfigField("String", "GLOBAL_STREAM_URL", "\"$globalStreamUrl\"")
        buildConfigField("int", "BRAND_COLOR", "0xFF$brandRgb")
        resValue("color", "tiro_brand", "#$brandRgb")
        buildConfigField("boolean", "DEVICES", "$devices")
        // Play Integrity 所用的 Google Cloud 项目编号；没提供时不附带来源证明，注册的账号不能领取应用专属优惠
        buildConfigField("long", "PLAY_PROJECT", "${(findProperty("meeting.PLAY_PROJECT") as String?)?.toLong() ?: 0L}L")
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
    }
    buildFeatures { compose = true; buildConfig = true; resValues = true }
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
    implementation("com.google.android.play:integrity:1.7.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
