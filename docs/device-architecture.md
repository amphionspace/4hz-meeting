# 外接录音设备（录音背贴）架构

本文说明 Android 端「设备」模块的分层、职责和关键约定。网页版 `web/device/` 按同样的边界拆分。

## 1. 目标

- **设备层不认识会议**：设备模块只负责连接、状态、控制和取回录音；会议联动、按键策略在上层编排。
- **单一状态源**：对外只暴露一个不可变的 `DeviceState`（`StateFlow`），界面只做渲染，不再从十几个可变字段拼状态。
- **协议与传输可单测**：组帧、校验、解析是纯函数；GATT 收发与业务逻辑分开。
- **文案只在界面边界**：设备层返回错误枚举，中文提示由界面层映射。

## 2. 包结构

```
ai.fourhz.meeting
├─ device/                     与具体设备型号无关
│  ├─ DeviceState.kt           状态模型：LinkState（sealed）、RecorderState、DeviceInfo、Operation、DeviceError
│  ├─ DeviceEvent.kt           事件：RecordingStarted / RecordingStopped / Dropped
│  ├─ DeviceManager.kt         对外唯一入口（门面）：扫描、连接/等待唤醒、命令、下载；持有 StateFlow<DeviceState> 与事件流
│  ├─ DeviceStore.kt           持久化：已保存设备、已同步的录音、按键录音策略
│  ├─ PenRadios.kt             （release/debug 各一份）选用蓝牙扫描器或调试用模拟背贴
│  └─ aipen/                   AI PEN 协议实现（固件 1.2.5 实测差异见 §5）
│     ├─ PenLink.kt            传输接口 PenLink（open/command/receive/close）与扫描接口 PenRadio
│     ├─ AiPenCodec.kt         纯函数：组帧、CRC16、应答解析、状态/电量/容量/USB/时间/列表解析
│     ├─ AiPenTransport.kt     PenLink 的 GATT 实现：连接、订阅、串行命令队列（Mutex）、通知分发
│     ├─ AiPenSession.kt       一次连接的生命周期：握手、状态归并、看门狗、录音控制确认、列表、下载
│     ├─ AiPenScanner.kt       扫描与候选排序
│     └─ FrameLog.kt           收发帧诊断记录（默认关闭）
├─ service/
│  ├─ PenMeetings.kt           背贴会议与同步（见 §4.1）：用户意图 + 设备状态 → 对账发命令；取回队列
│  └─ DeviceService.kt         背贴录音/取回期间的前台服务（connectedDevice）
└─ ui/device/
   ├─ DevicePage.kt            WebView 宿主、权限申请、action → DeviceManager
   └─ DevicePageState.kt       DeviceState → 共享页面 JSON（展示器）
```

依赖方向只能自上而下：`ui → service → device → device.aipen`。`device` 不依赖 `service`、`ui`、`data` 中的会议类型。

## 3. 状态模型

```kotlin
sealed interface LinkState {
    object Idle                                   // 没有连接，也没在等
    data class Scanning(val candidates: List<Candidate>)
    data class WaitingForWake(val device: SavedDevice)   // 系统 autoConnect 挂起，按键唤醒后自动连上
    data class Connecting(val device: SavedDevice)
    data class Connected(val device: SavedDevice, val responsive: Boolean)
}

data class RecorderState(
    val mode: Mode,            // UNKNOWN / IDLE / RECORDING / PAUSED
    val seconds: Int,          // 背贴给的时长（暂停不计）
    val receivedAt: Long,      // 本机收到时刻，界面据此本地走秒
    val file: String?,         // 录音中文件名（来自 0x07）
    val switchingTo: Mode?,    // 已发出控制、等待背贴进入的模式
)

sealed interface Operation { Connecting; Control; Listing; Downloading(name, progress); Saving; SettingUsb }
```

- 界面上的「已连接 / 无响应 / 等待唤醒 / 正在连接」只由 `LinkState` 决定；录音卡只由 `RecorderState` 决定。
- 录音卡的重建签名只用 `mode / source / switchingTo / responsive`；秒数变化只更新计时文字，避免按钮在手指按下时被替换。

## 4. 关键流程

| 流程 | 负责的类 | 说明 |
|---|---|---|
| 连接 | `DeviceManager → AiPenSession.open` | GATT 建立即为 `Connected`；读不到录音状态不断开，看门狗继续补查 |
| 休眠与自动重连 | `AiPenSession` 报告 `Dropped(TIMEOUT)` → `DeviceManager` 转 `WaitingForWake` | 背贴空闲约 5 分钟关闭射频（断开码 8）。App 无法唤醒不广播的设备，只能挂起 autoConnect，用户按键后自动连上（实测约 1 秒） |
| 状态同步 | `AiPenSession` | 三路归并为一份 `RecorderState`：0x07 主动上报（录音中约每 0.5 秒）、查询应答、看门狗（N 秒没收到任何帧才查询） |
| 录音控制 | `AiPenSession.control` | 发 0x80 后以背贴实际进入的模式为准：等主动上报或补查 0x07，超时给 `DeviceError.NOT_SWITCHED` |
| 取回录音 | `DeviceManager.sync` | 以列表比对为准（协议第 15 条）：连接或停止后读列表，未同步的文件按策略下载；不依赖「停止事件」，App 被杀或断开期间录的也不会漏 |
| 实时会议联动 | `MeetingDeviceLink` | 观察 `MeetingController.state`：会议开始且背贴已连接 → 开始录音；会议结束 → 停止并取回原音，保存到会议目录；背贴未连接时会议照常用手机麦克风，连上后再补开录音 |
| 按键录音 | `MeetingDeviceLink` + `DeviceStore.penButton` | 默认录完自动下载并导入转写；可选「开始时询问是否实时转写」「不处理」 |

## 4.1 背贴优先的会议流程（2026-12-21 与用户对齐，参考 Plaud）

用户面对的是「一条条会议」，不是「设备上的一个个文件」。背贴连着就用背贴录，录完自动取回、自动转写；设备页只做管理。

| 场景 | 行为 |
|---|---|
| App 启动 | 有已保存的背贴且有蓝牙权限 → 自动进入等待唤醒；蓝牙关了再开后重新等待 |
| 首页「开始会议」按钮 | 写明这次用什么录：「用背贴录音」/「用手机录音」；背贴在等待唤醒时提示「按一下背贴」，并可「改用手机录音」 |
| 背贴已连接时开始会议 | 背贴 0x80 开始录音；会议页显示背贴计时、暂停/继续/停止、电平（0xA8）；不需要麦克风权限、联网或已配置转写 |
| 结束 | 背贴停止 → 自动取回该文件（列表按文件名匹配）→ 去掉 512 字节私有头写入会议目录 → 走现有导入转写；首页列表显示「同步中 → 转写中」，不卡在等待页 |
| 实时文字 | 背贴协议不能边录边传音频。默认不做实时；设置里可开「同时用手机实时转写」，会后仍以背贴原音为准 |
| 背贴上按键录音 | 按设置（默认「录完自动下载并转写」）：连上后按列表比对，未同步的自动取回转写 |
| 去重 | 背贴上的文件保留不删（用户决定）；本机持久化「已同步」集合，键为 地址 + 文件名 + 大小，会议保存成功后才标记；首次连接时把背贴上已有的文件记为已见，不自动转写历史录音 |
| 进程存活 | 录音和取回阶段都放进前台服务（类型 connectedDevice）；开始时落盘「会议 ↔ 背贴文件名」，重启后靠 0x07 文件名和列表恢复 |
| 转写排队 | 导入转写是单任务；背贴录音开始不受转写占用影响，取回后的转写排队执行 |
| 按键录音设置 | 设备页「设备设置 → 按键录音自动转写」，默认开；关掉时录的音记为已见，之后再打开也不会一次补转积压的录音 |
| 设备页标记 | 已取回转写的录音标「已转写」；只记为已见的历史录音不标 |
| 清除本机数据 | 同时忘记背贴、同步记录、进行中的背贴会议和本机副本；背贴上的录音不动 |

**对账（PenMeetings.reconcile）**：会议页只记录用户意图（开始、暂停、结束、隐藏），每次设备状态变化时比对「想要的」和「背贴实际的」再发命令，而不是在按钮里直接发。这样可以覆盖：背贴未唤醒时点开始（唤醒后才发 0x80，最多试 3 次，仍不开始就提示）；走远断开时点结束（连回后补发停止）；在背贴上直接停止（连回后按文件名认出这场）；App 被杀后重启（从持久化恢复会议并继续计时）。会议开始时间取用户点开始的时刻，导入后会议时间不变成导入时间。取回先写 `filesDir/pen-sync/<背贴地址>/<文件名>.part`，完成后改名；转写失败重试时直接用本机副本，转写开始后才标记已同步，导入结束删除副本。

**多台背贴**：同一时间只保持一条连接。`DeviceManager.awaitKnown` 对所有已保存的背贴各开一条系统自动连接的链路同时等待，第一条连上的胜出、其余关闭（`PenChoice.toAwait`）；每条链路的回调只在它是当前连接时生效。背贴会议（`PenLive.address`）属于开会的那台：`PenMeetings` 把它设为 `DeviceManager.owner`，后台只等这台；`reconcile` 和「录音已停止」事件只认这台（`PenOwnership.commands`）。取回队列以「地址 + 文件名」为键，只取当前连着的那台上的录音，本机已有副本的随时可转写（`PenOwnership.next`）；会议标题、开始时间同样按「地址 + 文件名」记录，旧版本按文件名记的也认。移除背贴发 `DeviceEvent.Forgotten`，队列里它还没取回的录音一并去掉。最近连上时间另存（`pen_devices_used`），用于排序，不改旧格式。

待验证：长录音（≥ 40 分钟）蓝牙下载是否会被 5 分钟休眠打断，必要时改用 0x84 续传偏移或 0x87 Wi‑Fi 传输。

## 5. AI PEN 固件 1.2.5 与文档的差异（实测 2026-12-21）

| 项目 | 文档 | 实测 |
|---|---|---|
| 列表通知头 | `FF 03 55` | `FF` + 两字节大端长度，末尾多 2 字节 |
| 音频数据通道 | FFF2 | **FFE2**（全部 1631 包） |
| 0x07 录音中长度 | 32 字节 | 41 字节（文件名 36 字符） |
| 0xA5 开 USB 应答 | `A5 00` | 不回；以 0x73 读回为准 |
| 列表时间戳 | Unix 秒 | 本地墙上时间按 UTC 编码 |
| 首次电量 | — | 可能为 0，复读正常 |
| 空闲休眠 | 未说明 | 约 5 分钟，已连接也会休眠；FFF0 的 0x07 查询、FFE0 的 0x02 查询都不能阻止（实测仍在最后一次传输后 5 分钟断开）；按键唤醒后 autoConnect 约 1 秒自动连上 |
| 下载速率 | — | 约 30 KB/s（765 KB 用时 26 秒）；1 小时录音约 8 分钟 |
| 录音中推送 | — | 0x07 约每 0.5 秒，0xA8 电平约每秒 11 次（FFE2） |

## 6. 诊断

`FrameLog` 默认关闭，在设备页隐藏入口或调试构建中开启；写入应用外部目录 `files/pen/trace.log`（`adb shell cat /sdcard/Android/data/ai.fourhz.meeting/files/pen/trace.log`），只记十六进制帧，音频包只记包头，在后台线程写入。vivo 等机型屏蔽第三方 App 的 logcat，真机排查依赖这份记录。

### 模拟背贴（仅调试包）

调试包在 `files/pen/simulate.on` 存在时，用 `device/sim/SimulatedPen` 代替蓝牙扫描器。它走同一套 `PenLink` 接口、编出真实帧（分包列表、488 字节音频包、512 字节私有头），状态持久化在 `files/pen/sim/state.json`，所以 App 被杀后背贴状态不丢。音频取 `files/pen/sim.wav`（16 kHz 单声道），没有就生成正弦音。正式包里没有这部分代码。

```sh
export ANDROID_SERIAL=emulator-5600          # 只对模拟器操作
D=/sdcard/Android/data/ai.fourhz.meeting/files
# 先启动一次 App 让它自己建好目录（shell 先建的目录 App 读不到），再推文件
adb push sim.wav $D/pen/sim.wav && adb push on.txt $D/pen/simulate.on
adb shell am broadcast -a ai.fourhz.meeting.debug.PEN -p ai.fourhz.meeting --es do button   # 按键：开始/停止
```

动作：`button` `pause` `wake` `sleep` `near` `away`（走远，背贴继续录）`stop`（在背贴上停止，不连手机）`drop` `files --ei n 60` `rate --ei bps 30000` `sleepAfter --ei s 300` `reset`。转写服务地址和 Key 可推到 `files/debug/connection.key`（一行 Key，读后即删，调试包专用）。

## 7. 测试

- `AiPenCodec`：真机帧样本（上表各项）做单测。
- `AiPenSession`：用假的 `AiPenTransport` 驱动状态归并、看门狗、控制确认、休眠断开。
- 网页 `tests/web/device.cjs`：假背贴覆盖超长状态帧、按键主动上报、走秒、FFE2 音频。
- 模拟器验收（2026-12-21，调试包 + 模拟背贴）：配对与 5/60 条列表；会议开始/暂停/继续/结束 → 取回 → 去头 → 转写出 2 人 5 句；按键录音自动转写与关闭后不处理；未唤醒点开始 → 按键后真正开始；走远时结束 / 走远时在背贴上停止；录音中与取回中杀进程恢复；取回中背贴休眠后重取；手机会议进行时背贴录音排队；清除本机数据；0.4.9 正式包覆盖升级到 0.5.0。
- 真机验收矩阵：App 开始/暂停/继续/停止；背贴按键开始/停止；录音中连接；离开页面再回来；休眠后按键自动重连；走远再回来；实时会议联动。
