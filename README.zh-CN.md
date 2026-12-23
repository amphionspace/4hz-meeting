<div align="center">

# 4Hz 会议

**多人会议转写：分清谁在说话，按人出文字。提供安卓 App 和网页版。**

[English](README.md) · **简体中文**

[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84.svg)](#安卓-app)
[![Release](https://img.shields.io/github/v/release/amphionspace/4hz-meeting)](https://github.com/amphionspace/4hz-meeting/releases/latest)

</div>

4Hz 会议录下一场会议，分出不同的说话人，按人整理成文字；注册过声纹的人直接按名字显示。录音和文字保存在本机。

本仓库**只有客户端**：安卓 App，以及网页版和它的本机小服务。分人和转写由托管的 **4Hz 多人会议转写服务**完成，服务端暂不开源，使用前需要 API Key（见[获取 API Key](#获取-api-key)）。

## 目录

- [主要功能](#主要功能)
- [工作原理](#工作原理)
- [快速开始](#快速开始)
- [安卓 App](#安卓-app)
- [iOS App](#ios-app)
- [网页版](#网页版)
- [配置](#配置)
- [从源码构建](#从源码构建)
- [目录结构](#目录结构)
- [数据与隐私](#数据与隐私)
- [测试](#测试)
- [常见问题](#常见问题)
- [文档](#文档)
- [参与贡献](#参与贡献)
- [许可证](#许可证)

## 主要功能

- **按人出文字**：每个人说满约 2 秒清晰的话后，他说的话就归到他名下；同一句话只出现在一个人名下。
- **声纹**：常来开会的人注册一次，以后每场会议一开口就按名字显示；在会议详情里给说话人起名字时可以顺手存入声纹库。
- **多种收音设备**：手机麦克风、USB 录音笔和领夹麦、有线或蓝牙耳机，以及 AI PEN 蓝牙录音背贴。
- **背贴优先**：连着 AI PEN 背贴时，会议用背贴录音，结束后自动取回并转写。
- **按文字找录音**：在所有会议里搜一句话，跳到那句并只播放那一段。
- **导入录音**：已有的音频文件（m4a、mp3、wav 等）走同一条转写链路。
- **用自己的大模型做总结**：接入任意 OpenAI 兼容接口，用内置或自建模板生成纪要、待办、简报。
- **本地优先**：音频和文字存在本机；Key 在安卓上用 Android Keystore 加密，网页版由本机服务保管，不进网页。

## 工作原理

```
 收音设备                     客户端                                    转写服务（托管）
┌──────────────────┐  PCM   ┌──────────────────────────────────┐  WebSocket  ┌──────────────────┐
│ 手机麦克风        │ 16 kHz │ 安卓 App（直连）                   │ ──音频帧──▶ │ 分人、声纹比对、   │
│ USB / 蓝牙麦克风  │ ─────▶ │   或                              │             │ 按人转写          │
│ AI PEN 录音背贴   │        │ 网页 ──▶ 本机小服务（持有 Key）     │ ◀──事件──── │                  │
│ 导入的录音文件    │        └──────────────────────────────────┘             └──────────────────┘
└──────────────────┘                     │
                                         ▼
                    按人出字 → 保存录音、文字和总结
```

1. **开始**：客户端连上转写服务；识别名单里有声纹的话，由服务端比对。
2. **会中**：音频按实时速度分帧推送（安卓 App 每帧 200 ms，网页版每帧 100 ms）。服务端陆续返回不分人的实时文字、初步分人结果，以及每个人注册完成（约 2 秒语音）后按人的定稿。
3. **结束**：客户端发出结束信号，等服务端处理完最后几句（最多 3 分钟，也可以不等），录音和文字存到本机。
4. **会后**：打开了「会后自动总结」的话，用默认模板和大模型生成一份总结。

客户端开发者请看协议要点：[docs/protocol.zh-CN.md](docs/protocol.zh-CN.md)。

## 快速开始

| | 安卓 App | 网页版 |
|---|---|---|
| 适合 | 现场开会、外接录音笔或背贴、锁屏后台录音 | 在电脑上开会、整理会议记录 |
| 运行方式 | 装 APK，直接连转写服务 | 本机跑一个 Python 小服务，用 Chrome / Edge 打开 |
| Key 保存在 | 手机里，用 Android Keystore 加密 | 电脑上的 `~/.4hz-meeting/keys/` |
| 收音设备 | 手机麦克风、USB 设备、有线 / 蓝牙耳机、AI PEN 背贴 | 电脑能识别的麦克风 |

**安卓**：在 [Releases](https://github.com/amphionspace/4hz-meeting/releases/latest) 下载最新 APK，安装后填入 API Key，点「开始会议」。

**网页版**：

```bash
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python server/server.py        # 然后打开 http://127.0.0.1:18765/
```

## 安卓 App

系统要求：Android 8.0 及以上。

### 安装

- 把 APK 发到手机上点开安装；系统提示「未知来源」时，允许这一次安装。
- 或用电脑安装：手机打开 USB 调试，运行 `adb install -r 4Hz-meeting-x.y.z.apk`。vivo、OPPO、小米等品牌会在手机上弹确认框，要先解锁再点「继续安装」。
- 有新版本时首页会提示，覆盖安装即可，会议记录保留。0.3.1 及更早的版本用调试证书签名，升级前要先卸载。

### 第一次使用

1. 打开 App，看完说明后进入「连接服务」，填入 **API Key**，服务地址一般不用改。
2. 点「测试并保存」。
3. 按提示允许麦克风和通知权限。没有通知权限，锁屏后就看不到录音进度。

### 开会

1. 点「开始会议」。按钮上方写明这次用什么录：手机还是 AI PEN 背贴。
2. 每个人注册完成后出现「说话人 1、2…」。可以只改这场会议里的显示名，也可以把同一个人被分成的两个编号合并。
3. 切换「对话」（所有人按时间排）和「分人」（竖屏一人一页，横屏一人一栏）。没认出是谁的话放在「未确认说话人」里，不会丢。
4. **正在说**：列表下方的「正在说」区域显示还没说完的那句话，字随识别逐步出现，先标「识别中」不标人；这句定稿后移进上面的列表并标上说话人。服务撤回的暂稿会淡出，不会留在记录里。
5. **断网**：网络断开时录音照常保存，页面提示「正在重新连接」，连上后从断开处接着转写，不丢字、说话人编号不变。断开超过约 5 分钟，转写停止但录音继续；结束后在会议详情里点「重新转写」补上文字。
6. 锁屏或切到后台都会继续录，通知栏显示时长，也能直接结束。
7. 点「结束」，整理完最后几句后自动保存并打开会议详情。结束时如果正好断网，连上后会自动补完。

### 收音设备

用 USB-C 连上录音笔、领夹麦或耳机，在「我的 → 录音与热词 → 收音设备」里选中它，之后会记住。会中设备断开时自动改用手机麦克风，录音不中断，重新连上后切回。蓝牙耳机走通话链路，音质不如 USB 设备。

### AI PEN 蓝牙录音背贴

支持 AI PEN 协议的录音背贴（已在固件 1.2.5 上验证）。

1. **配对一次**：按一下背贴按键唤醒，打开「我的 → 设备管理 → 搜索背贴」，允许附近设备权限后连接。之后 App 会在后台等待背贴，按一下按键约 1 秒自动连上。
2. **开会**：背贴连着时，「开始会议」直接用背贴录音，会议页显示背贴计时、电平，以及暂停、继续、结束。背贴未唤醒时会提示按一下按键，连上后自动开始。
3. **结束**：录音通过蓝牙自动取回并转写，首页显示进度（等待取回、取回中、转写中、失败可重试）。背贴上的文件不删除。
4. **在背贴上按键录的音**：下次连上时自动取回并转写，可在「设备管理 → 设备设置 → 按键录音自动转写」关闭。首次配对时背贴上已有的录音不会自动转写，需要的话在设备页手动下载。
5. 背贴约 5 分钟无操作会休眠。会中走远断开时背贴继续录音；这时也可以结束会议，连回后 App 自动停止并取回。

**多台背贴**

- 一部手机可以保存多台背贴，但同一时间只连一台。平时 App 在后台同时等所有已保存的背贴，按哪台的按键就连哪台；要指定某一台，在「设备管理 → 我的设备」里点它的「连接」。
- 用背贴开的会议属于开会用的那台：会中只控制、只取回这台，后台也只等它。这时连上的如果是另一台，会议页会提示按一下会议那台的按键。
- 每条要取回的录音记着来自哪台背贴，只从那台取；那台没连上时首页显示「按一下 xx 的按键继续」，不会标成失败。不同背贴上的同名文件互不影响。
- 移除某台背贴时，它上面还没取回的录音一并从队列里去掉（已取回到手机的照常转写），App 继续等其余的背贴。

**一台背贴配多部手机**：背贴同一时间只连一部手机，哪部先连上由系统决定。按键录音自动转写的去重记录在各自手机上，所以两部手机都会各自取回并转写同一条按键录音。只想由一部手机处理的话，在另一部手机上关掉「按键录音自动转写」，或者移除这台背贴。

设备页和网页版共用（`web/device/`）。在支持 Web Bluetooth 的 Chrome 中（HTTPS 或本机地址）打开「设置 → 设备管理」也能连接背贴、下载并导入录音。

### 声纹

连接转写服务后，进入「我的 → 声纹管理」录三段单人语音，或导入约 18 秒的清晰录音；也可以在会议详情里长按一句话 →「给某某改名字」，勾选「同时存入声纹库」，App 会用这场会议里 TA 约 18 秒的发言直接注册（不够时提示补录）。**先取得本人同意**：服务端会按你的 API Key 保存姓名和注册音频。

新注册的声纹自动加入识别名单，之后每场会议和导入都会比对，最多 8 人；在声纹管理里用每人右侧的开关调整，首页的「声纹识别」也能改。识别名单保存在本机，切换转写服务或 Key 时清空。

### 找到并回听说过的话

- **搜所有会议**：首页右上角的搜索。不区分大小写和全角半角。结果列出会议、说话人、时间和原文片段，点一条就打开那场会议、定位到这句并只播放这一句。
- **会内搜索**：会议详情右上角的搜索，可上一处 / 下一处，点「播放这句」。
- **回放**：点一句话从这句开始播；长按一句话可以只播放这一句、复制、改成其他人说的、给说话人改名字。
- 转写不完整的会议可以**重新转写**，也可以**导出**文字。

### 导入录音

点「导入录音」选择音频文件（Preview 服务单个文件最长 3 小时），可以改会议名称，选择转写完成后生成总结。文件按原速转写，用时等于录音时长；可以点「后台继续」，通知栏能看到进度。

### 会议总结

总结由**你自己配置**的大模型生成，App 直接调用它的接口，转写服务不参与。

1. **添加大模型**：在「我的 → 大模型」选服务商（DeepSeek、通义千问、Kimi、智谱 GLM、豆包、硅基流动、OpenAI、OpenRouter）后填 Key；或选「中转站 / 自定义」填 OpenAI 兼容接口地址。常见的地址填法错误会自动纠正，模型列表可以从接口拉取。保存前点「测试」。
2. **热词**：「我的 → 录音与热词」里的热词转写时会用，也会交给大模型，帮助写对人名和术语。
3. **模板**：内置会议纪要、待办清单、简报、客户沟通 4 个，也可以自建。用「## 标题」写出想要的小节，会议标题、时间、发言人和完整转写会自动附上。
4. **自动总结**：打开后每场会议（包括导入的录音）保存后自动生成；也可以在详情页随时换模板、换模型再生成。

长会议会先分段提炼再合并。失败时写明原因（Key 无效、模型名不对、超时等），可以重试。

## iOS App

[`ios/`](ios/) 是原生 SwiftUI 版（iPhone，iOS 17 及以上）。转写协议、声纹库和总结模板与安卓一致，会议只存在手机上。

包含：录音实时转写、导入音频、会议列表和详情、会内和跨会议搜索并单句回听、给说话人起名并存入声纹库、声纹管理和注册录音、会议总结、热词。不包含 AI PEN 蓝牙录音背贴。

Key 存在 iOS 钥匙串里（仅本机，不进备份）。锁屏后继续录音；导入转写时切到后台会暂停，约 5 分钟内回到 App 会接着同一场会话继续。

### 构建

需要 Xcode 26 或更新版本，没有第三方依赖。

```bash
cd ios
cp Config/Signing.xcconfig.example Config/Signing.xcconfig   # 填 DEVELOPMENT_TEAM；这个文件不进 git
open FourHzMeeting.xcodeproj
```

在模拟器上跑单测：

```bash
xcodebuild test -project FourHzMeeting.xcodeproj -scheme FourHzMeeting \
  -destination 'platform=iOS Simulator,name=iPhone 17 Pro' CODE_SIGNING_ALLOWED=NO
```

版本号、构建号和默认服务地址在 `ios/Config/Base.xcconfig`（`MEETING_VERSION`、`MEETING_BUILD`、`MEETING_HOST`）。每次上传 App Store Connect 都要把 `MEETING_BUILD` 加 1。Bundle ID 是 `ai.fourhz.Openday`，派生项目请换成自己的。

## 网页版

需要 Python 3.10 及以上，以及 Chrome 或 Edge。

```bash
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python server/server.py        # 然后打开 http://127.0.0.1:18765/
```

在「我的 → 服务与密钥」填入 API Key，保存在电脑的 `~/.4hz-meeting/keys/`，不会进浏览器。

**为什么要本机小服务**：浏览器的 WebSocket 不能带鉴权头，把 Key 放进网页就等于公开给所有打开页面的人。所以由本机服务保管 Key，再把音频转发给转写服务。它只监听 `127.0.0.1`，并校验 Host / Origin。

网页版的核心流程和安卓一致：开会录音、导入录音、看历史会议、合并说话人标签、逐句调整归属、用自己的大模型识别姓名。

## 配置

### 转写服务环境

| 环境 | 流式地址 |
|---|---|
| Preview | `wss://solution.preview.fourhz.cn/v1/multi-speaker-separation/realtime` |
| 测试 | `wss://solution.test.fourhz.cn/v1/multi-speaker-separation/realtime` |
| 正式（安卓默认） | `wss://solution.fourhz.cn/v1/multi-speaker-separation/realtime` |

各环境使用各自签发的密钥。安卓在「我的 → 转写服务 → 修改地址」切换；声纹库跟随转写服务，原有会议保留。

### 网页版环境变量

| 变量 | 作用 | 默认 |
|---|---|---|
| `FOURHZ_STREAM_KEY` | 转写服务 API Key | — |
| `FOURHZ_STREAM_URL` | 转写服务流式地址 | `wss://playground.amphion.top/speaker-enroll/v1/stream?sample_rate=16000` |
| `FOURHZ_PORT` | 本机端口 | `18765` |
| `FOURHZ_SETTINGS_DIR` | 设置和 Key 的目录 | `~/.4hz-meeting` |

网页版使用 Solution 服务时，把 `FOURHZ_STREAM_URL` 设为上表中的地址。页面里保存的密钥按服务地址隔离；用环境变量指定密钥时，请和地址一起设置。

## 从源码构建

### 安卓

需要 JDK 17 及以上，以及 Android SDK（compileSdk 36、build-tools 36.0.0）。Gradle 由 `gradlew` 自动下载。

```bash
cd android
echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties   # 改成你的 SDK 位置
./gradlew testDebugUnitTest            # 单元测试（含真实事件流回放）
./gradlew assembleRelease              # 产物：app/build/outputs/apk/release/app-release.apk
```

> 工程路径里有中文等非 ASCII 字符时，部分 Gradle / aapt 版本会出错。可以把整个仓库复制到纯英文路径再构建（构建会读取仓库根目录的 `web/device/` 和 `CHANGELOG.md`）。

构建参数（`-P参数=值` 或写到 `~/.gradle/gradle.properties`）：

| 参数 | 作用 | 不传时 |
|---|---|---|
| `meeting.ENV` | `preview`、`test` 或 `production` | `production` |
| `meeting.STREAM_URL` | App 默认的转写服务地址（用户仍可修改） | 托管服务地址 |
| `meeting.KEYSTORE` | 正式签名证书路径 | 调试证书，只适合自测 |
| `meeting.KEYSTORE_PASSWORD` / `meeting.KEY_ALIAS` / `meeting.KEY_PASSWORD` | 证书密码、别名、密钥密码 | — |
| `meeting.GIT_SHA` | 不在 git 目录里构建时，「关于」里显示的提交号 | `git rev-parse` |

调试包内置模拟背贴，没有硬件也能测试背贴流程，用法见 [docs/device-architecture.md](docs/device-architecture.md)。正式包不含这部分代码。

### 签名与发版

对外发布的每个版本都要用同一个正式证书签名。签名不同不能覆盖安装，用户只能卸载重装，本机会议记录会丢失。

```bash
keytool -genkeypair -v -keystore meeting-release.jks -alias meeting \
        -keyalg RSA -keysize 2048 -validity 10000

./gradlew assembleRelease \
  -Pmeeting.KEYSTORE=/绝对路径/meeting-release.jks \
  -Pmeeting.KEYSTORE_PASSWORD=*** -Pmeeting.KEY_ALIAS=meeting -Pmeeting.KEY_PASSWORD=***
```

证书文件和密码不要提交到仓库；证书丢失后，同一个包名就再也发不了升级包。

发新版本：

1. 改 `android/app/build.gradle.kts` 里的 `versionCode`（每次加 1）和 `versionName`，在 [CHANGELOG.md](CHANGELOG.md) 写上这一版的改动；它会打进安装包，在「我的 → 关于 → 更新记录」显示。
2. 先提交再构建，「关于」里会显示提交号和构建时间。
3. 在 GitHub 发布 `vX.Y.Z` 标签，附上 APK 并设为 **Latest**。「检查更新」只读取标为 Latest 的正式版本，草稿和预发布不会提示。

反馈问题时，请在「我的 → 关于」点「复制版本信息」，里面有版本、构建号、提交号、构建时间、系统和机型。

### 改品牌

| 要改的 | 位置 |
|---|---|
| App 名 | `android/app/src/main/res/values/strings.xml` |
| 包名 | `android/app/build.gradle.kts` 的 `applicationId`（改了就是另一个 App） |
| 图标 | `android/app/src/main/res/mipmap-*`、`drawable/` |

## 目录结构

```
4hz-meeting/
├── android/                    安卓 App（Kotlin + Jetpack Compose）
│   └── app/src/
│       ├── main/java/ai/fourhz/meeting/
│       │   ├── audio/          收音、收音设备、导入文件解码与重采样
│       │   ├── stream/         WebSocket 客户端、事件折叠（事件 → 界面状态）
│       │   ├── service/        前台服务、会议流程、背贴会议与同步
│       │   ├── device/         与设备型号无关的设备层；device/aipen/ 是 AI PEN 实现
│       │   ├── data/           设置（Key 加密）、会议存储、声纹、转写搜索
│       │   ├── summary/        模型、模板、提示词、OpenAI 兼容接口、后台任务
│       │   └── ui/             会议列表、会议中、详情、搜索、设置、设备
│       ├── debug/              模拟背贴和调试钩子（仅调试包）
│       └── test/               单元测试和真实事件流回放
├── web/                        网页版（原生 JS，无构建步骤）
│   ├── transcription/          事件处理（规则与安卓一致）
│   ├── recording/ settings/ core/ styles/
│   └── device/                 与安卓共用的设备页
├── server/                     网页版的本机小服务（Python）
├── tests/                      本机服务单测、浏览器用例（Playwright）
└── docs/                       协议与设计说明
```

## 数据与隐私

| 数据 | 去向 |
|---|---|
| 会议音频 | 实时发送到你配置的转写服务；服务端 API 会话不落盘 |
| 声纹（姓名、注册音频） | 取得本人同意后保存在转写服务端，按 API Key 管理；只比对识别名单里的人 |
| 会议总结 | 会议标题、发言人、转写文字和你设置的热词从本机直接发给你选的大模型；总结存在本机 |
| 识别姓名（网页版） | 配了大模型时，转写文字会发给它，用来从自我介绍里认出名字 |
| 录音和文字 | 只存在本机：网页版在浏览器 IndexedDB，安卓在 App 私有目录（不进系统备份） |
| 背贴录音 | 保存在背贴上；为转写取回的副本在导入后删除 |

## 测试

```bash
.venv/bin/python tests/run_server_tests.py        # 本机服务
.venv/bin/python tests/run_web_tests.py           # 浏览器用例（需要 Playwright）
cd android && ./gradlew testDebugUnitTest         # 安卓
```

## 常见问题

| 现象 | 处理 |
|---|---|
| 一直没有按人出文字 | 每个人要说满约 2 秒清晰的话；环境吵、多人同时说时会更慢 |
| 提示「API Key 无效」 | 到设置里重新填写；录音已经保存，改好后在详情里重新转写 |
| 提示「网络断了，正在重新连接」 | 不用操作。录音照常保存，网络约 5 分钟内恢复就会接回同一场会话，补发断开期间的录音，说话人编号不变 |
| 提示「网络断开太久，转写已停止」或「转写中断」 | 录音照常保存，会后在详情里重新转写 |
| 总结提示「接口地址或模型名不对」 | 地址填到 `/v1` 为止（不带 `/chat/completions`），模型名按服务商文档填写 |
| 收音设备列表里没有我的录音笔 | 确认它是 USB 音频设备（插电脑能当麦克风用），并用支持数据的 USB-C 线或 OTG 转接头连接 |
| 背贴连不上 | 按一下背贴按键唤醒并靠近手机；背贴同一时间只能连一台手机 |
| adb 安装报 `INSTALL_FAILED_ABORTED: User rejected permissions` | 解锁手机，在手机上点「继续安装」 |
| 装不上新版本 | 签名不同，要先卸载旧版（本机数据会丢） |

## 文档

| 文档 | 内容 |
|---|---|
| [docs/protocol.zh-CN.md](docs/protocol.zh-CN.md) | 转写服务协议的客户端要点 |
| [CHANGELOG.md](CHANGELOG.md) | 更新记录 |
| [android/README.md](android/README.md) | 安卓开发说明 |
| [docs/device-architecture.md](docs/device-architecture.md) | 设备层、AI PEN 协议实测、模拟背贴 |
| [docs/android-design.md](docs/android-design.md) | 安卓交互设计 |

## 获取 API Key

转写服务由 Amphion 托管。需要 Key 请在本仓库提 Issue 说明用途，或联系维护者。Key 不要写进代码、提交到仓库或放进网页。

## 参与贡献

欢迎提 Issue 和 Pull Request，中英文都可以。

- 报 Bug 时请附上「我的 → 关于 → 复制版本信息」和复现步骤。
- 改动尽量聚焦，提交前跑一下上面相关的测试。
- 依赖服务端事件的客户端行为请遵循 [docs/protocol.zh-CN.md](docs/protocol.zh-CN.md)，并保持安卓与网页版处理规则一致。

## 许可证

[Apache-2.0](LICENSE)
