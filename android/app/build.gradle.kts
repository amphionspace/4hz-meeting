plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 默认的多人会议转写服务地址；自建或换环境：./gradlew assembleRelease -Pmeeting.STREAM_URL=wss://…
val streamUrl = (findProperty("meeting.STREAM_URL") as String?) ?: "wss://playground.amphion.top/speaker-enroll/v1/stream"

android {
    namespace = "ai.fourhz.meeting"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "ai.fourhz.meeting"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "DEFAULT_STREAM_URL", "\"$streamUrl\"")
    }
    buildFeatures { compose = true; buildConfig = true }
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
