# 4Hz 会议 · 安卓 App

Kotlin + Jetpack Compose，包名 `ai.fourhz.meeting`，minSdk 26。直接用 WebSocket（OkHttp）连多人会议转写服务，不需要本机服务。交互设计见 [docs/android-design.md](../docs/android-design.md)。安装、使用、打包与签名的完整说明见[根目录 README](../README.zh-CN.md)（[English](../README.md)），这里只写开发相关的内容。

## 构建

需要 JDK 17+ 和 Android SDK（compileSdk 36、build-tools 36.0.0）。

```bash
cd android
echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties   # 按你的 SDK 位置改
./gradlew testDebugUnitTest assembleDebug                    # app/build/outputs/apk/debug/app-debug.apk
```

> 工程路径里有中文等非 ASCII 字符时，部分 Gradle / aapt 版本会出错，可以先复制到 ASCII 路径再构建。

可选参数（`-P` 或 `~/.gradle/gradle.properties`）：

| 参数 | 作用 |
|---|---|
| `meeting.STREAM_URL` | 默认的转写服务地址（用户也能在 App 里改） |
| `meeting.KEYSTORE` / `meeting.KEYSTORE_PASSWORD` / `meeting.KEY_ALIAS` / `meeting.KEY_PASSWORD` | 正式签名；不给时 release 用调试证书签名，只适合自测 |

## 结构

| 路径 | 内容 |
|---|---|
| `stream/MeetingReducer.kt` | 把服务端事件折叠成界面状态（纯 Kotlin，规则与网页版 `meeting-transcriber.js` 一致） |
| `stream/StreamClient.kt` | WebSocket 收发；音频按实时推，积压超过约 2 秒停推（只算音频，不被大的文字帧误判） |
| `audio/AudioSources.kt` | 麦克风（AudioRecord 16 kHz，可指定收音设备、会中切换、断开自动回到手机麦克风）和导入文件（MediaCodec 解码、下混、重采样） |
| `audio/InputDevices.kt` | 收音设备列表（手机麦克风、有线耳机、USB、蓝牙），按「类型 + 产品名」记住用户的选择，重新插拔后仍能认出；蓝牙走 SCO |
| `service/` | 前台服务（锁屏、后台不停）和整场会议的流程：录音落盘 → 转写 → 收尾 → 保存 |
| `data/` | 设置（Key 用 Keystore 加密；大模型列表每个 Key 单独加密，老版本的单个大模型设置会自动迁移成列表）、会议（JSON + wav；总结单独存 `summaries.json`，后台生成时不会和详情页的改动互相覆盖） |
| `summary/` | 会议总结：模型 / 模板 / 内置模板、提示词（按人合并转写，超过约 2 万字分段提炼再合并）、OpenAI 兼容接口调用（错误转成可操作的提示）、后台任务（会后自动或手动触发） |
| `ui/` | 会议列表、会议中、会议详情、设置（含声纹管理）、收音设备选择（`InputDeviceUi.kt`） |

## 测试

- `MeetingReducerTest`：事件折叠的各条规则。
- `SummaryPromptTest`：总结用的转写整理、长会议分段不丢字、模板和总结的存取。
- `OverlapReplayTest`：回放线上服务对「三人抢话」录音推送的 490 条真实事件，按回归打分方法检查：每句在且只在一个人名下、同一个人始终是同一个说话人。服务端行为变了需要重新录事件（`test/resources/overlap-events.jsonl`，音频字段已清空）。

已在 Android 14 模拟器上走通：首次设置与 Key 校验、导入转写（前台 / 后台 / 通知栏进度与结束）、会中改名与合并、结束收尾与保存、回放与改归属、断网只录音、进程被杀后找回录音、重新转写、跨会议认出同一个人。模拟器麦克风没有真人说话，实时麦克风的转写效果需要真机验证。
