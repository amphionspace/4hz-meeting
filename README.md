# 4Hz Meeting · 多人会议转写

开会时自动分辨谁在说话，按人出文字；记住起过名字的人，下次开会直接认出来。提供**网页版**（浏览器 + 本机小服务）和**安卓 App**。

- 每个人说满约 2 秒清晰的话，就开始按人出文字；同一句话只出现在一个人名下。
- 实时中间结果、定稿替换、说话人合并、未确认说话人的原文都按服务端事件处理。
- 录音和文字保存在本机：可以回放（点一句从这句播）、改某句的归属、导出文字。
- 导入录音：按原速走同一条转写链路（服务端按实时处理，转写用时等于录音时长）。
- 可选「自动认名字」：接你自己的 OpenAI 兼容大模型，从对话里认出名字、修正错字；不开或失败都不影响转写。

> 本仓库是客户端。分人和转写由托管的**多人会议转写服务**（speaker-enroll）完成，服务端暂不开源，使用需要 API Key（见下文「获取 API Key」）。

## 目录

| 目录 | 内容 |
|---|---|
| `web/` | 网页版（会议页、历史记录、人物记忆、设置） |
| `server/` | 本机小服务：提供网页、保管 Key、把网页音频中转给转写服务（浏览器 WebSocket 不能带鉴权头） |
| `android/` | 安卓 App（Kotlin + Jetpack Compose，直连转写服务），见 [android/README.md](android/README.md) |
| `tests/` | 服务端单测、网页 Playwright 用例 |
| `docs/` | [协议要点](docs/protocol.md)、[安卓交互设计](docs/android-design.md)、[整理规划](docs/PLAN.md) |

## 网页版：运行

需要 Python 3.10+ 和 Chrome / Edge。

```bash
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python server/server.py        # 打开 http://127.0.0.1:18765/
```

第一次打开后在「设置 → 服务与密钥」填入 API Key（保存在 `~/.4hz-meeting/keys/`，不会进浏览器）。也可以用环境变量：

| 变量 | 作用 | 默认 |
|---|---|---|
| `FOURHZ_STREAM_KEY` | 转写服务 API Key | — |
| `FOURHZ_STREAM_URL` | 转写服务流式地址 | `wss://playground.amphion.top/speaker-enroll/v1/stream?sample_rate=16000` |
| `FOURHZ_PORT` | 本机端口 | `18765` |
| `FOURHZ_SETTINGS_DIR` | 设置和 Key 的目录 | `~/.4hz-meeting` |

本机服务只监听 `127.0.0.1`，并校验 Host / Origin，只接受本机页面的请求。

## 安卓 App

见 [android/README.md](android/README.md)。不需要本机服务，App 直接连转写服务；Key 用 Android Keystore 加密保存在手机上。

## 获取 API Key

转写服务由 Amphion 托管。需要 Key 请在本仓库提 Issue 说明用途，或联系仓库维护者。

## 数据去向

- **会议音频**：实时发送到你配置的转写服务。服务端 API 会话不落盘。
- **记住的人**：声音和名字只存在本机；开会时发给转写服务，用来认人。
- **自动认名字**（可选）：开启后，转写文字会发给你配置的大模型。
- **录音和文字**：只保存在本机（网页版在浏览器 IndexedDB，安卓在 App 私有目录）。

## 测试

```bash
.venv/bin/python tests/run_server_tests.py                 # 服务端
.venv/bin/python tests/run_web_tests.py                    # 网页（需要 Playwright：npm i -g playwright）
cd android && ./gradlew testDebugUnitTest                  # 安卓（含真实事件流回放）
```

## 许可证

[Apache-2.0](LICENSE)
