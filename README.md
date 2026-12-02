# 4Hz Meeting · 多人会议转写

开会时自动分辨谁在说话，按人出文字；给说话人起过名字后，下次开会直接认出来。提供**安卓 App** 和**网页版**两种客户端。

- 每个人说满约 2 秒清晰的话，就开始按人出文字；同一句话只出现在一个人名下。
- 可以用手机麦克风，也可以接录音笔、领夹麦、录音背贴等 USB 设备或蓝牙耳机收音。
- 录音和文字保存在本机：可以回放（点一句从这句播）、改某句的归属、导出文字。
- 导入录音：已有的录音文件按原速走同一条转写链路，用时等于录音时长。
- 可选「自动认名字」：接你自己的 OpenAI 兼容大模型，从对话里认出名字、修正错字；不开或失败都不影响转写。

> 本仓库只有客户端。分人和转写由托管的**多人会议转写服务**完成，服务端暂不开源，使用前需要 API Key（见「获取 API Key」）。

---

## 目录

1. [整体流程](#整体流程)
2. [选哪个客户端](#选哪个客户端)
3. [安卓 App：安装和使用](#安卓-app安装和使用)
4. [安卓 App：打包](#安卓-app打包)
5. [网页版：运行和使用](#网页版运行和使用)
6. [文件夹结构](#文件夹结构)
7. [数据去向](#数据去向)
8. [获取 API Key](#获取-api-key)
9. [测试](#测试)
10. [常见问题](#常见问题)

---

## 整体流程

```
 收音设备                    客户端                                   转写服务（托管）
┌──────────────┐   PCM    ┌───────────────────────────────┐  WebSocket  ┌──────────────────┐
│ 手机麦克风     │ 16 kHz  │ 安卓 App（直连）                 │ ──音频帧──▶ │ 分人、注册声纹、   │
│ 录音笔 / 背贴  │ ──────▶ │   或                            │             │ 按人转写          │
│ USB / 蓝牙麦   │         │ 网页 ──▶ 本机小服务（持有 Key）   │ ◀──事件──── │                  │
│ 导入的录音文件 │         └───────────────────────────────┘             └──────────────────┘
└──────────────┘                     │
                                     ▼
              界面：按人出字、说话人列表 → 结束后保存录音和文字 → 记住有名字的人
```

一场会议的步骤：

1. **开始**：客户端连上转写服务。如果之前记住过一些人，就把这些人的声音样本发过去，用来认人。
2. **会中**：音频每 100 ms 发一帧，按实时速度推送。服务端陆续返回各种事件：
   - 不分人的实时文字（界面显示「正在听…」）
   - 初步分人结果
   - 某个人攒够约 2 秒声音后完成注册，之后他说的话按人出定稿
   - 认出上次会议里的人，或者认为是疑似，等你确认
3. **结束**：客户端发出结束信号后，等服务端把最后几句处理完，最多等 3 分钟，也可以选择不等直接保存。录音和文字存到本机。
4. **会后**：给说话人起过名字的，会把他的声音样本记到「人物」里，下次开会自动认出。

协议细节见 [docs/protocol.md](docs/protocol.md)。

## 选哪个客户端

| | 安卓 App | 网页版 |
|---|---|---|
| 适合 | 现场开会、外接录音笔或背贴、锁屏后台录音 | 电脑上开会、在电脑上整理会议记录 |
| 运行方式 | 装 APK，直接连转写服务 | 本机跑一个 Python 小服务，用 Chrome / Edge 打开 |
| Key 保存在 | 手机里，用 Android Keystore 加密 | 电脑上的 `~/.4hz-meeting/keys/` |
| 收音设备 | 手机麦克风、USB 设备、有线 / 蓝牙耳机 | 电脑能识别的麦克风 |

---

## 安卓 App：安装和使用

系统要求：Android 8.0 及以上。

### 安装

1. 把 APK 发到手机上（微信、飞书、数据线都可以），点开安装。系统提示「未知来源」时，允许这一次安装。
2. 或者用电脑安装：手机打开 USB 调试，然后运行 `adb install -r 4Hz-meeting-x.y.z.apk`。部分品牌（vivo、OPPO、小米等）会在手机上弹确认框，要先解锁手机，再点「继续安装」。

### 第一次使用

1. 打开 App，看完说明后进入「连接服务」，填入 API Key。转写服务地址一般不用改。
2. 点「测试并保存」，提示连接成功即可。
3. 第一次开会时，系统会请求麦克风和通知权限，都要允许：
   - 没有麦克风权限就录不了音。
   - 没有通知权限，锁屏后就看不到录音进度。

### 选收音设备（录音笔、背贴等）

1. 用 USB-C 线或转接头把录音笔、领夹麦、录音背贴连到手机上。也可以连蓝牙耳机。
2. 进入「设置 → 收音设备 → 更换」，选中这台设备。选好后会记住，以后每场会议默认都用它。
3. 开会时，状态栏下方会显示「收音：设备名 ›」，这是实际在用的设备。点一下可以在会中换成别的设备。

几种情况的处理：

- **选「自动」**：交给系统决定。插上 USB 设备或耳机时，系统一般会自动切过去。
- **设备会中断开**：自动改用手机麦克风，录音不中断，并提示「所选收音设备已断开」；重新连上后自动切回。
- **用蓝牙耳机**：会走通话链路，音质不如 USB 设备，录音期间耳机处于通话模式。多人会议建议用 USB 设备或手机麦克风。

### 开会

1. 在「会议」页点「开始会议」，就开始录音和转写。
2. 每个人说满约 2 秒后，顶部会出现「说话人 1、2…」。
3. 会中可以对说话人做这些操作：
   - **起名字**：点说话人。
   - **合并**：同一个人被分成了两个编号时，把它们合成一个。
   - **确认或否认**：说话人带「? 待确认」时，表示疑似以前认识的人，由你确认是不是。
4. 锁屏或切到后台都会继续录，通知栏能看到时长，也能直接从通知栏结束。
5. 点「结束」后整理最后几句话，整理完自动保存，并进入会议详情。

### 导入录音

在「会议」页点右上角 **⋮ → 导入录音**，选一个音频文件（m4a、mp3、wav 等），最长 4 小时。文件按原速转写，用时等于录音时长，可以退到后台等它完成。

### 会后

- **回放**：在会议详情里点一句话，从这一句开始播放。
- **改归属**：长按一句话，改成另一个人说的。
- **导出**：导出整场会议的文字。
- **记住人**：长按说话人可以起名字并记住他。
- **重新转写**：转写不完整的会议可以重新转写。
- **人物页**：看所有记住的人，可以改名、删除。

---

## 安卓 App：打包

需要 JDK 17 或以上，以及 Android SDK（compileSdk 36、build-tools 36.0.0）。Gradle 会由 `gradlew` 自动下载。

```bash
cd android
echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties   # 改成你的 SDK 位置（Windows 写 C\:\\Users\\…\\Android\\Sdk）
./gradlew testDebugUnitTest            # 单元测试（含真实事件流回放）
./gradlew assembleRelease              # 打包
# 产物：app/build/outputs/apk/release/app-release.apk
```

> 工程路径里有中文等非 ASCII 字符时，部分 Gradle / aapt 版本会报错。可以先把 `android/` 复制到纯英文路径再打包。

### 打包参数

在命令行用 `-P参数=值` 传入，或者写到 `~/.gradle/gradle.properties`：

| 参数 | 作用 | 不传时 |
|---|---|---|
| `meeting.STREAM_URL` | App 里默认的转写服务地址（用户仍可在 App 里改） | 托管服务地址 |
| `meeting.KEYSTORE` | 正式签名证书文件路径 | 用调试证书签名，只适合自测 |
| `meeting.KEYSTORE_PASSWORD` / `meeting.KEY_ALIAS` / `meeting.KEY_PASSWORD` | 证书密码、别名、密钥密码 | — |

### 正式签名（对外分发时必须做）

调试证书签名的包可以安装使用，但不能上架应用市场。以后如果换成别的证书签名，用户也没法覆盖升级，只能卸载重装，本机的会议记录会跟着丢失。所以对外发之前，先生成自己的证书并**妥善保管**：

```bash
keytool -genkeypair -v -keystore meeting-release.jks -alias meeting \
        -keyalg RSA -keysize 2048 -validity 10000

./gradlew assembleRelease \
  -Pmeeting.KEYSTORE=/绝对路径/meeting-release.jks \
  -Pmeeting.KEYSTORE_PASSWORD=*** -Pmeeting.KEY_ALIAS=meeting -Pmeeting.KEY_PASSWORD=***
```

证书文件和密码不要提交到仓库。证书一旦丢失，同一个包名就再也发不了升级包。

### 发新版本

1. 改 `android/app/build.gradle.kts` 里的 `versionCode`（每次加 1）和 `versionName`。
2. 用同一个证书打包，再把 APK 发给用户。覆盖安装后，本机的会议和人物都会保留。

### 改品牌（可选）

| 要改的 | 位置 |
|---|---|
| App 名 | `android/app/src/main/res/values/strings.xml` |
| 包名 | `build.gradle.kts` 的 `applicationId`（改了就是另一个 App，和旧版不能互相覆盖安装） |
| 图标 | `android/app/src/main/res/mipmap-*`、`drawable/` |

更多开发细节见 [android/README.md](android/README.md)，交互设计见 [docs/android-design.md](docs/android-design.md)。

---

## 网页版：运行和使用

需要 Python 3.10 及以上，以及 Chrome 或 Edge。

```bash
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python server/server.py        # 然后打开 http://127.0.0.1:18765/
```

第一次打开后，在「设置 → 服务与密钥」填入 API Key。Key 保存在电脑的 `~/.4hz-meeting/keys/`，不会进浏览器。也可以用环境变量配置：

| 变量 | 作用 | 默认 |
|---|---|---|
| `FOURHZ_STREAM_KEY` | 转写服务 API Key | — |
| `FOURHZ_STREAM_URL` | 转写服务流式地址 | `wss://playground.amphion.top/speaker-enroll/v1/stream?sample_rate=16000` |
| `FOURHZ_PORT` | 本机端口 | `18765` |
| `FOURHZ_SETTINGS_DIR` | 设置和 Key 的目录 | `~/.4hz-meeting` |

本机服务只监听 `127.0.0.1`，并校验 Host / Origin，只接受本机页面的请求。

**为什么要本机小服务**：浏览器的 WebSocket 不能带鉴权头。如果把 Key 放进网页，任何打开页面的人都能拿到。所以由本机服务保管 Key，再把音频转发给转写服务。

使用流程和安卓版一样：
- 「开始录音」开会。
- 「导入」转写已有的录音。
- 「记忆」看历史会议。
- 「人物」管理记住的人。
- 在录音栏里可以选麦克风。

---

## 文件夹结构

```
4hz-meeting/
├── README.md                 本文件：使用、打包、结构、流程
├── LICENSE                   Apache-2.0
├── requirements.txt          网页版本机服务的 Python 依赖
├── version.json              网页版版本号
│
├── android/                  安卓 App（Kotlin + Jetpack Compose）
│   ├── README.md             开发说明
│   ├── build.gradle.kts / settings.gradle.kts / gradlew   构建脚本
│   └── app/
│       ├── build.gradle.kts  包名、版本号、签名、默认服务地址
│       └── src/
│           ├── main/java/ai/fourhz/meeting/
│           │   ├── MainActivity.kt / MeetingApp.kt   入口、全局对象
│           │   ├── audio/      收音：AudioSources（麦克风、导入文件解码重采样）、InputDevices（收音设备列表与切换）
│           │   ├── stream/     StreamClient（WebSocket 收发、积压控制）、MeetingReducer（事件 → 界面状态）
│           │   ├── service/    MeetingService（前台服务、通知栏）、MeetingController（一场会议的完整流程）
│           │   ├── data/       Settings（设置，Key 加密）、MeetingStore（会议 JSON + wav）、People（人物记忆）
│           │   └── ui/         会议列表、会议中、详情、人物、设置、收音设备选择
│           ├── main/res/       图标、文案、备份规则
│           └── test/           单元测试 + 真实事件流回放（resources/overlap-events.jsonl）
│
├── web/                      网页版前端（无构建步骤，原生 JS）
│   ├── index.html / app.js   页面和总流程
│   ├── transcription/        meeting-transcriber.js：事件 → 按人出字（规则与安卓 MeetingReducer 一致）
│   ├── recording/            录音、麦克风选择、波形、说话人面板、草稿恢复
│   ├── people/               人物记忆、说话人分栏、大模型认名字
│   ├── memory/               历史会议列表与详情
│   ├── settings/             大模型等设置
│   ├── core/                 文字节奏、通知等通用模块
│   └── styles/               样式（含手机端）
│
├── server/                   网页版的本机小服务（Python）
│   ├── server.py             静态页面 + /api/*，只接受本机请求
│   ├── speaker_stream.py     把网页音频中转到转写服务（带鉴权头）
│   ├── session_base.py       会话管理
│   ├── conversation_search.py 可选的大模型调用（摘要、认名字）
│   └── paths.py / app_version.py
│
├── tests/
│   ├── run_server_tests.py   本机服务单测入口
│   ├── run_web_tests.py      网页 Playwright 用例入口
│   ├── server/               Python 单测
│   └── web/                  浏览器用例（*.cjs）
│
└── docs/
    ├── protocol.md           转写服务协议的客户端要点
    ├── android-design.md     安卓交互设计
    └── PLAN.md               开源整理记录
```

## 数据去向

| 数据 | 去哪里 |
|---|---|
| 会议音频 | 实时发送到你配置的转写服务；服务端 API 会话不落盘 |
| 记住的人（声音样本、名字） | 存在本机；开会时发给转写服务，用来认人 |
| 自动认名字（可选） | 开启后，转写文字会发给你配置的大模型 |
| 录音和文字 | 只存在本机：网页版在浏览器 IndexedDB，安卓在 App 私有目录（不进系统备份） |

## 获取 API Key

转写服务由 Amphion 托管。需要 Key 请在本仓库提 Issue 说明用途，或联系仓库维护者。Key 不要写进代码、提交到仓库或放进网页。

## 测试

```bash
.venv/bin/python tests/run_server_tests.py                 # 本机服务
.venv/bin/python tests/run_web_tests.py                    # 网页（需要 Playwright：npm i -g playwright）
cd android && ./gradlew testDebugUnitTest                  # 安卓
```

## 常见问题

| 现象 | 处理 |
|---|---|
| 一直没有按人出文字 | 每个人要说满约 2 秒清晰的话；环境太吵、多人同时说时会更慢 |
| 提示「API Key 无效」 | 到设置里重新填写；这场录音已经保存，改好后可以在详情里重新转写 |
| 提示「网络不稳，转写已暂停」 | 录音照常保存，会后可以重新转写 |
| 收音设备列表里没有我的录音笔 | 确认它是 USB 音频设备（插电脑能当麦克风用），并用支持数据的 USB-C 线或 OTG 转接头连接；只能充电的线不行 |
| adb 安装失败 `INSTALL_FAILED_ABORTED: User rejected permissions` | 手机锁屏或没点确认；解锁后重新安装，在手机上点「继续安装」 |
| 换了签名后装不上 | 签名不同不能覆盖安装，要先卸载旧版（本机数据会丢） |

## 许可证

[Apache-2.0](LICENSE)
