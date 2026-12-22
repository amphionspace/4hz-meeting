# 多人会议转写服务：客户端要点

[English](protocol.md) · **简体中文**

## Android 0.4.0 实时分人

默认连接 `wss://solution.preview.fourhz.cn/v1/multi-speaker-separation/realtime`。生产构建添加 `-Pmeeting.ENV=production`，主机切换为 `solution.fourhz.cn`。自建地址优先使用 `meeting.STREAM_URL`，以同一实时路径结尾时使用新协议。

客户端在首个文本帧发 `start`、`api_key`、`sample_rate:16000`、低延迟与长会话选项。收到 `ready` 后发送 PCM16LE，按返回的能力决定是否发送已知说话人。结束时发送 `stop` 并等待 `done`。用 `speaker_id` 和 `segment_id` 更新逐人结果，按 `final` 区分中间结果和定稿。未归属定稿由服务端补转并更新剩余文字。空定稿会清除该行。遇到相邻片段重复的完整暂稿且没有对应定稿时，客户端在会后标为待核对。

实时协议下客户端还要注意：

- **Preview 服务不发热词**：在 `solution.preview.fourhz.cn` 上，`start.hotwords` 会让按人识别不再参考说话人的声音，定稿出现空白和重复。安卓对 Preview 不带热词，网页中转在实时协议下不转发热词帧；热词改为会后总结时交给大模型，用来改正同音字。
- **段结束后**：`segment` 到达时撤掉这一段的 `partial`，之后迟到的 `partial` 不再显示，否则同一句话会出现两遍。低延迟模式下 `segment.turns[].text` 带着每一轮听到的文字：有说话人编号的显示成这个人的初步行，没有编号的显示为这一段的未确认行，并逐字扣掉已被按人转写认领的部分。
- **候选说话人的重复暂稿**：服务端会为同一段的几个候选说话人各识别一遍，定稿前几个人名下常是同一句暂稿，最后只留一人（其他人收到空定稿）。内容相同或一句是另一句开头的暂稿只显示一份：优先这一段轮次里开口的人，其次文字较长的。这一段已经有人的按人文字时，`partial` 不再显示。
- **定稿之后**：同一说话人同一段收到定稿后（空定稿也算），迟到的暂稿不再显示；之后再来的定稿照常替换（合并或重新识别后服务端会重发）。
- **`transcript_failure`**：这个人这一段之前听到的文字（轮次文字，没有就用暂稿）作为他这段的定稿保留；什么都没听到时才标「这段没有识别出来」。
- **`merge`**：留下的人用两者中较早的显示编号（安卓）。
- 一直没注册上的人，到 `done` 时只有轮次文字，转成定稿保留。

## 网页及旧服务

完整协议以服务端文档为准：`curl -H "Authorization: Bearer <key>" https://playground.amphion.top/speaker-enroll/v1/docs`（Markdown，和线上同一版本）。下面是客户端实现时最容易出错的部分，网页版（`web/transcription/meeting-transcriber.js`）和安卓版（`android/.../stream/MeetingReducer.kt`）都按这些规则实现。

## 一场会议的时序

1. 连接 `wss://…/v1/stream?sample_rate=16000`，请求头 `Authorization: Bearer <key>`。收到 `ready` 后记下 `session_id`（反馈问题时附上）和 `reference_ready_seconds`（注册门槛，现为 2 秒，不要写死）。
2. 第一帧音频之前可选地发：`llm`（大模型）、`hotwords`（全局热词，≤ 30 个）。`known_speakers`（已知的人）可以分几条发，开会中也可以。
3. 推音频：二进制帧，PCM s16le、单声道、16 kHz，每 100 ms 3200 字节，**按真实时间推**。积压时不要攒着一次猛推，客户端积压超过约 2 秒就停推、只保存本地录音。
4. 结束：发 `{"type":"stop"}`，继续收，依次收到 `profiles`、`done`；最多等 180 秒。

## 事件怎么变成界面

- 行以「说话人编号 + 段号」为键，按 `start` 排序；**段号是不透明字符串**（如 `"seg-12"`），不要当整数解析，也不要拿来排序。
- `partial`：不分人的实时文字，显示为「正在听…」，同段有结果后撤掉。
- `segment`：初步分人结果（未注册的人只有这个），显示为「初步」。
- `transcript_partial`：已注册的人这一段**到目前为止**的结果，常常整句改写；`text` 为空表示撤回。同段 `transcript` 到了就忽略它。
- `transcript`：定稿，替换同段的中间结果和初步结果。
- `transcript_edit`：大模型修正错字，原位替换。
- `plain_transcript`：不分人的整段原文。只在这一段还没有任何人的按人转写时保留（多是还没人注册好），否则那一段的话会一个字都没存下。
- `speakers`：**每次都是完整列表**。消失的编号说明已并到别人身上，删掉它的行；服务端随后用保留的编号重发。
- `speaker_merge`：把旧编号的数据改到新编号。
- `target_failure`：某人某段识别失败（不是没说话），可以在那里提示「这段没有识别出来」。
- `target_progress`：stop 之后还在等的段数，用来显示「还剩 N 段」。
- `error` 且 `code` 为 `gateway_closed`：服务中途关闭会话，之后的音频不再处理；保留已出的文字，会后标「转写不完整」。
- 编号形如 `spk_<毫秒>_<UUID>`，不透明；界面按第一次出现的顺序显示为「说话人 1、2、3」。

## 已知说话人

客户端已不做跨会议认人（「人物识别」已于 2026-12-21 下线）。网页版只在断线重连时，把本场会议之前注册好的人作为 `known_speakers` 交给新会话，认出后并回原编号；安卓不发。下面是服务端的协议要点。

- 发 `known_speakers`：`[{id, name, hotwords, audio}]`，`audio` 是单人干净语音的 base64 wav，时长在注册门槛到 30 秒之间，最多 20 位。**有一位不合格整批拒收**，发之前在本地筛干净。
- `speakers[].known` 不为空：认出了，`known.id` 是你给的 id；`speakers[].suspect` 不为空：疑似，服务端支持用 `confirm_known` / `reject_known` 回答，客户端目前不再询问。
- 会后 `profiles` 和会中的 `enrollment` 里有每个人的注册音频。

## 隐私

音频会发给服务端（API 会话不落盘）；启用大模型时转写文字会发给那个大模型；网页版断线重连时，本场已注册的人的声音会再发给服务端一次。这些要在 App 里如实告诉用户。
