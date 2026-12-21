# 多人会议转写开源版：整理规划

> 分支 `opensource/multi-speaker`，无历史（orphan），从 app-demo `main` 321f23f 的 `4hz/` 裁剪而来。
> 目标：只保留「多人实时会议转写」——自动分人、攒够声纹即注册、按人出字、跨会议认人、保存与回看；提供网页版和安卓 APK。
> **已下线（2026-12-21）**：文中的「人物识别 / 跨会议认人 / 人物记忆 / 记忆 / 自动认名字」已在安卓和网页下线，相关条目只作历史记录，见 [ui-redesign.md](ui-redesign.md) 3.1 和 `CHANGELOG.md`。
> 状态（2026-12-01）：P1、P2 完成，P3 完成主体（见第 6 节「完成情况」）；P4 的 README、协议文档、许可证已加，CI 和正式签名待做。
> 最新进度和交接见 `docs/HANDOFF.md`（2026-12-02，安卓 0.3.0）。

## 1. 保留什么、去掉什么

| 保留 | 去掉 |
|---|---|
| 实时录音 → speaker-enroll 流式服务 → 按人转写（中间结果、定稿、初步分人） | 峡谷 / 展台 / 英雄素材与语音（Riot 版权素材，必须去掉） |
| 说话人列表：注册进度、命名、疑似已知的人确认/否认、合并两个编号 | 情绪识别、对话助手、TTS、村长、自动选声 |
| 人物记忆：跨会议认人、人物热词、全局热词 | Whisper / MOSS 直连 / 本地模型 / 4Hz 目标声纹服务 |
| 录音保存、历史列表、回放、改单句归属、导出文字 | 人脸、姿态、摄像头、插件系统、网页热更新 |
| 大模型认姓名、修错字（可选，用户自带 OpenAI 兼容接口） | 鸿蒙、Mac、Windows 客户端，现有原生安卓 App（`ai.fourhz.mobile`） |
| 新写的原生安卓 APK（直连流式服务） | `vendor/interaction`、`models/`、COCO 测试图片 |

## 2. 目标仓库结构

```
4hz-oss/
├── README.md            一页说明：能做什么、怎么跑、需要什么服务
├── LICENSE              待定（建议 Apache-2.0）
├── docs/
│   ├── PLAN.md          本文件
│   ├── android-design.md  APK 交互设计
│   ├── protocol.md      客户端视角的流式协议（从 MEETING_GUIDE 整理）
│   └── privacy.md       音频、文字、人物记忆分别去了哪里
├── web/                 网页版（多人会议页）
├── server/              本机中转：持有 key、静态页面、/api/speaker-stream、可选大模型
├── android/             原生安卓 App（Kotlin + Compose）
└── tests/               服务端单测 + 网页 Playwright 用例 + 安卓单测
```

## 3. 迁移清单

### 3.1 网页（约 15k 行 → 3–4k 行）

保留：`transcription/meeting-transcriber.js`、`transcription/transcriber.js`（去掉 `/api/token`）、`people/*`、`recording/*`、`memory/*`（脑图/总结视情况）、`core/{text-flow,choices,notices,markdown-view,client-profile}.js`、`styles/*`；
从 `features/exhibition/` 挪出 `recording-view.js`（说话人面板）和 `mic-devices.js`（麦克风选择）。

需要动手术的耦合点：

| 位置 | 处理 |
|---|---|
| `app.js:570` 六选一的转写器 | 只留 `new MeetingTranscriber` |
| `app.js:21,126,175,553–654,825–858` | 删峡谷、摄像头字幕、展台预览流程 |
| `app.js:385,686–760` | 删情绪、后台转写、`currentEmotion` |
| `app.js:331–344` | 导航去掉对话页 |
| `app.js:867` 导入音频 | 现在只存不转写，见待定 4 |
| `assistant/conversation-search.js` | 把大模型设置的读写抽到 `settings/llm.js` |
| `meeting-transcriber.js:461`、`people-memory.js:551`、`core/client-profile.js`、`core/notices.js`、`settings/extra-settings.js` | 去掉 exhibition / 肖像 / 情绪 / 自动选声分支 |
| `index.html` | 删对应脚本、摄像头、对话页、插件与情绪设置页；保留大模型三项、说话人上限、列数 |

### 3.2 本机中转 server（约 1000 行 → 约 300 行）

- 保留接口：`POST /api/speaker-stream`（key/status/start/chunk/poll/confirm_known/reject_known/hotwords/merge/speaker/stop/abort）、`/api/health`、`/version.json`、静态文件；可选 `/api/conversation-{default,key,answer}`。
- 保留模块：`speaker_stream.py`、`preview_transport.py`（只留 `Session/Sessions` 基类，可直接并进 speaker_stream）、`paths.py`、`conversation_search.py`（可选）。
- 服务地址改成配置项（环境变量 + 设置页），不写死。

### 3.3 必须清理的内部信息

内部服务地址、内部仓库与部署说明、从其他本机项目读取密钥的代码、对象存储地址、注释和测试里的真实人名、公司现场照片、第三方游戏素材都已删除或换成虚构内容。提交前用关键词清单（内部域名、人名、手机号、邮箱、密钥前缀）扫描整个仓库，零命中才提交。

### 3.4 测试

- 服务端：`test_speaker_stream.py`、`test_bundled_keys.py` 中相关部分。
- 网页：`meeting-*`、`speaker-merge*`、`speaker-panel-edit`、`speaker-columns-layout`、`people-*`、`person-audio-samples`、`llm-naming`、`live-recognition`、`all-day-recording`、`recording*`、`history`、`mic-guard`、`memory-*`、`responsive-recording`、`mobile-recording-layout`。
- 不带：`canyon-*`、`exhibition-*`、`rift-npc`、已知失败名单里测已删服务的用例。
- 安卓：把 `people-relink` 的推导规则、帧校验规则移植成 JVM 单测；协议用录好的事件流回放测试（不依赖线上服务）。

## 4. 分阶段

| 阶段 | 内容 | 完成标准 |
|---|---|---|
| P0 规划 | 本文件 + APK 交互设计；拍板待定项 | 待定项都有结论 |
| P1 网页 + 中转 | 迁入保留文件、做手术、清理内部信息 | 上面列出的网页/服务端测试全过；`overlap`（三人抢话）回归和 main 结果一致；扫描零命中 |
| P2 安卓 MVP | 服务设置 → 开会 → 实时按人出字 → 结束 → 保存 → 回看 | 真机 30 分钟会议不断、息屏不停；事件回放单测通过 |
| P3 安卓完整 | 人物记忆、跨会议认人、疑似确认、合并、热词、大模型、导出、反馈 | 两场会议第二场开头即认出第一场的人 |
| P4 发布 | README、协议文档、隐私说明、许可证、CI（单测 + 扫描 + APK 构建）、Release 签名 | 新人照 README 从零跑通网页版和 APK |

## 5. 已定（2026-12-01）

1. **服务端暂不开源**：开源版 = 客户端（网页 + 本机中转 + 安卓）+ 托管的多人会议转写服务。服务地址可配置，默认 `wss://playground.amphion.top/speaker-enroll/v1/stream`；README 写明需要 API key 及获取方式。
2. **名字**：仓库 `4hz-meeting`，App 名「4Hz 会议」（英文 4Hz Meeting），安卓包名 `ai.fourhz.meeting`（与现有 `ai.fourhz.mobile` 不冲突）。
3. **许可证**：Apache-2.0。
4. **导入音频：要做**。服务按实时速度处理，导入的文件按原速推流转写：显示进度和预计剩余时间，期间可离开页面（安卓靠前台服务继续）；中途取消则保存已转写部分并标「转写不完整」。网页版和安卓都做。
5. **大模型认名字：保留**，默认关闭、用户自填；任何失败都不影响录音、分人和转写。
6. **品牌**：先保留 4Hz 名称和 Logo；去掉公司现场照片。
7. **托管**：GitHub。清理扫描零命中后再建仓库推送。

## 6. 完成情况（2026-12-01）

| 项 | 状态 | 怎么验证的 |
|---|---|---|
| 网页 + 本机中转裁剪（只留多人会议） | 完成 | 服务端单测 40 个、网页 Playwright 35 个全过；真实服务跑「三人抢话」回归：24/30 归人、一致率 1.0、同句多人 0，和原 main 完全一致 |
| 网页导入录音转写 | 完成 | `tests/web/import-transcribe.cjs`：按原速推流、播完自动保存、不开麦克风；关掉实时转写时只存原音频 |
| 网页手机端返回键 | 完成 | `tests/web/back-navigation.cjs`：子页面按系统返回回到列表，不离开网页 |
| 安卓：设置与 Key 校验、会议、结束收尾、保存、详情回放、改归属、导出、删除 | 完成 | Android 14 模拟器逐项走通（见 android/README.md） |
| 安卓：导入录音、重新转写、后台与通知栏 | 完成 | 模拟器：导入 111 秒三人录音，后台完成后自动进详情，31 行 3 人 |
| 安卓：断网只录音、进程被杀找回录音 | 完成 | 模拟器关网络、强杀进程后重开 |
| 安卓：跨会议认人（人物记忆） | 完成（简化） | 有名字的说话人会后记住（会中或会后长按起名都行）；第二场开头即认出并显示名字 |
| 安卓：事件折叠规则 | 完成 | 单测 9 个 + 真实事件回放：25/30 归人、同句多人 0、一致率 1.0 |
| 安卓：自动认名字（大模型） | 完成 | 用真实服务验证 `llm` 帧被接受（enabled、无 llm_error），转写不受影响；测试录音里没有自我介绍，没测到认出名字 |
| 安卓：真机麦克风长时间会议 | 未验证 | 模拟器麦克风没有真人说话，需要真机 30 分钟测试 |
| 安卓：疑似已知的人的确认/否认 | 有界面，未实测 | 测试录音里没有出现疑似 |
| CI、正式签名、应用商店素材 | 未做 | — |

### 鸿蒙手机实测（2026-12-01，HarmonyOS 6.0，系统浏览器访问网页版）

纯血鸿蒙不能装 APK，测的是网页版手机界面（hdc 反向端口转发，手机访问 127.0.0.1）。

| 项 | 结果 |
|---|---|
| 实时录音（Mac 外放三人录音、手机麦克风收音） | 3 人都认出并按人出字；归人 21/30、归属一致率 0.9；有 2 句同时出现在两人名下（单喇叭外放三个人的声音，服务端在声学抢话下的表现，数字直送是 0） |
| 暂停 / 继续 / 保存 / 不保存 | 正常；暂停期间不发送音频（麦克风图标仍亮，通道未关） |
| 导入录音（系统文件选择器） | 正常，按原速转写、播完自动保存，录音名用文件名 |
| 跨会议认人 | 第二场开头即认出；人物在详情里改名「王凯」后，第三场实时录音直接按名字显示 |
| 记忆列表、详情、回放、发言时间轴、人物详情、改名（中文输入）、设置、运行健康 | 正常 |
| 大模型摘要 / 认名字 | 每场会议的摘要生成正常；认名字的抽取请求 3/3 正确（当时还有的全天总结已于 2026-12-06 去掉，只做每场会议的总结和整理） |

在手机上发现并已修：系统返回键直接离开网页（现回到记忆列表）、弹出键盘时底部导航挡住输入框、底栏三项挤在左边、设置分类换行错位、热词框不满宽、未配大模型时显示「正在等待整理」的假状态、导入确认用了删除样式的红按钮、「设为我」死入口。

已知未改：网页录音（webm）的原生播放器进度条位置不准（浏览器对 MediaRecorder 文件缺时长，回放和跳转正常）。

与交互设计稿的差异（按实现更新过设计稿）：会后「核对说话人」页简化为「有名字的人自动记住 + 详情页长按说话人起名」；「重新转写」生成一场新的会议，不覆盖原来的；会议存储用 JSON + wav 文件，没有用 Room。
