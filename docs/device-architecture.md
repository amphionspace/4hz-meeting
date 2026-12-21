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
│  └─ aipen/                   AI PEN 协议实现（固件 1.2.5 实测差异见 §5）
│     ├─ AiPenCodec.kt         纯函数：组帧、CRC16、应答解析、状态/电量/容量/USB/时间/列表解析
│     ├─ AiPenTransport.kt     GATT 连接、订阅、串行命令队列（Mutex）、通知分发
│     ├─ AiPenSession.kt       一次连接的生命周期：握手、状态归并、看门狗、录音控制确认、列表、下载
│     ├─ AiPenScanner.kt       扫描与候选排序
│     └─ FrameLog.kt           收发帧诊断记录（默认关闭）
├─ service/
│  └─ MeetingDeviceLink.kt     会议与设备联动（中介者）：实时会议开始/结束时控制背贴录音，按策略处理按键录音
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

## 7. 测试

- `AiPenCodec`：真机帧样本（上表各项）做单测。
- `AiPenSession`：用假的 `AiPenTransport` 驱动状态归并、看门狗、控制确认、休眠断开。
- 网页 `tests/web/device.cjs`：假背贴覆盖超长状态帧、按键主动上报、走秒、FFE2 音频。
- 真机验收矩阵：App 开始/暂停/继续/停止；背贴按键开始/停止；录音中连接；离开页面再回来；休眠后按键自动重连；走远再回来；实时会议联动。
