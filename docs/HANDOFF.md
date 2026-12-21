# 交接：安卓 App 当前进度（2026-12-02）

> **已下线（2026-12-21）**：文中的「人物识别 / 跨会议认人 / 人物记忆 / 记忆 / 自动认名字」已在安卓和网页下线，相关条目只作历史记录，见 [ui-redesign.md](ui-redesign.md) 3.1 和 `CHANGELOG.md`。

给接手的人或 agent。先读本文件，再看 `CHANGELOG.md`、`android/README.md` 和 `docs/PLAN.md` 第 6 节。

## 1. 代码在哪

- 发布仓库：GitHub 公司组织 `amphionspace/4hz-meeting` 的 `main`（目前是私有仓库），无历史的独立版本，每次改动直接提交到 `main`。
- 推送前跑一遍敏感信息扫描（内部地址、真实 Key、真名、内部仓库名），零命中再推。测试样例里的 Key 一律用明显的假值。
- 已发布的安装包按 `4Hz-meeting-<版本>.apk` 命名，**都是调试证书签名**。

## 2. 当前版本：0.3.1（构建 7）

App 的主体是会议录音、多人分人转写和会议总结。

| 版本 | 内容 |
|---|---|
| 0.2.3 | 每句时间按这个人自己开口的时间算，用的是 MOSS `segment.turns`；结尾没定稿的碎片不再存成乱码时间；同一处声音被两次识别成不同的字时，不再多出一行「未确认说话人」。代码在 `stream/MeetingReducer.kt`，单测在 `LineTimesTest.kt` |
| 0.3.0 | 去掉底部导航，首页只显示会议列表，设置入口在右上角齿轮。「人物识别」改成可选开关（设置 → 智能），默认关；打开时先用所选大模型实际调用一次，通过才算开启（`ui/PeopleSettingsUi.kt`）。关着时不发声纹、不认名字、会后也不记住人（`service/MeetingController.kt`）。总结模板改成整页查看和编辑，分「内置」和「我的模板」两组，加了适用场合、小节列表、插入小节，没保存就离开会先确认（`ui/TemplatesUi.kt`、`summary/SummaryModels.kt`） |
| 0.3.1 | 人物识别拆成两部分：「认出以前开过会的人」靠转写服务比对声音，默认开，不需要大模型；「自动认名字」可选，要大模型测试通过才能开（`data/Settings.kt` 的 `rememberPeople` / `llmEnabled`）。收紧两条会丢字的规则：短英文不再丢；自成一句的短话不当成「换了字」。首页卡片预览取概要第一句，只有待办时写成「待办：事项（负责人）」 |

## 3. 验证过什么

都在 Android 14 模拟器 `Meeting_OSS_Test` 上做。测试音频用 `~/Documents/项目/高交会/回归测试/音频`。

- **单元测试**：`cd android && ./gradlew -q testReleaseUnitTest`，39 个全部通过。
- **0.2.3 导入转写**：
  - three.wav（85 秒，3 人）：18 句都在，每句时间和参考稿相差不到 1 秒，没有重复，没有乱码行。
  - four.wav（22 秒，4 人）：12 句都在。
- **0.3.0 界面**：
  - 首页没有底栏，齿轮能进设置。
  - 人物识别：打开后测试调用通过，开关变为开启。
  - 模板：设为默认 → 复制并修改 → 插入小节 → 返回时弹出确认 → 保存，全部正常。
  - 关掉人物识别后导入 four.wav：说话人显示「说话人1」，没有「已记住」提示。

## 4. 没验证 / 待办（按优先级）

1. **真机长会议**：vivo 真机上 0.2.x 录过一场 22 分钟会议，并用 0.2.1 重新转写验证过文字不丢；0.3.x 还没在真机上走过实时录音。
2. **人物识别的测试失败路径**：大模型 Key 错误或地址不通时，「自动认名字」应保持关闭并在下方显示红字原因。这条没在模拟器上走过。
3. **正式签名证书**：目前的包是调试签名，换正式证书后已安装的用户要卸载重装。
4. **CI**：单测、敏感信息扫描、APK 构建都还没接。
5. **网页版**：没跟上安卓这几轮的界面改动（会议总结、模板、设置分组）。

## 5. 构建和打包

```bash
cd android
./gradlew -q testReleaseUnitTest
./gradlew -q assembleRelease   # 输出 app/build/outputs/apk/release/
```

- 安装包里会写入 GIT_SHA、BUILD_TIME 和 CHANGELOG.md，所以**先提交再打包**，否则「关于」页显示的是旧提交号。
- 每发一个包：`app/build.gradle.kts` 里 versionCode 加 1，CHANGELOG.md 加一节。
- 安装包按 `4Hz-meeting-<版本>.apk` 命名，复制到 release 目录。

## 6. 模拟器操作

- 启动：`~/Library/Android/sdk/emulator/emulator -avd Meeting_OSS_Test -gpu host -memory 2048 -no-snapshot-save -no-boot-anim -allow-host-audio`
  - 用软件渲染内存不够时会崩。
  - 卡死时，先 `kill -9` qemu 进程，再删掉 AVD 目录里的 `*.lock` 文件，然后重新启动。
- 把音频放进模拟器：`adb push <wav> /sdcard/Download/`，然后在 App 里点「导入录音」选择它。
- 当前模拟器的状态：
  - 人物识别：关。
  - 默认模板：会议纪要。
  - 另有一个测试时建的自建模板「会议纪要 副本」。

## 7. 约束（必须遵守）

- 提交说明里不写 Claude 署名，不加 Co-Authored-By，作者用仓库本地的 git 身份。
- 测试只用测试环境或自己的 Key，不在生产服务上压测。
- **识别出的文字一个字都不丢**：没分到人的话记在「未确认说话人」名下；任何去重、过滤规则都要有按字数验收的测试（见 `TextKeptTest`）。
- 没有用户当次明确同意，不要给任何群或个人发消息。
