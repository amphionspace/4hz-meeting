# Multi-speaker transcription service: notes for client developers

**English** · [简体中文](protocol.zh-CN.md)

This page lists what a client must get right when talking to the 4Hz multi-speaker transcription service. Both clients in this repository follow these rules: the web transcriber (`web/transcription/meeting-transcriber.js`) and the Android reducer (`android/.../stream/MeetingReducer.kt`).

## Android realtime protocol (Solution service)

The default address is production, `wss://solution.fourhz.cn/v1/multi-speaker-separation/realtime`. Pass `-Pmeeting.ENV=preview` or `test` to build against `solution.preview.fourhz.cn` or `solution.test.fourhz.cn`. A custom address set with `meeting.STREAM_URL` takes precedence; addresses ending in the same realtime path use this protocol.

- The first text frame sends `start` with `api_key`, `sample_rate: 16000`, and the low-latency and long-session options.
- After `ready`, send PCM16LE audio. Whether to send known speakers depends on the capabilities returned in `ready`.
- To finish, send `stop` and wait for `done`.
- Update per-speaker results by `speaker_id` and `segment_id`; `final` distinguishes interim results from final ones.
- Unattributed finals are re-transcribed by the service, which then updates the remaining text. An empty final removes that line.
- When a complete draft repeats across adjacent segments and never receives a final, the client marks it for review after the meeting.

Further rules for the realtime protocol (implemented on Android; the web app receives events converted to the earlier protocol by the local server, see below):

- **Hotwords.** Send them in `start.hotwords`. To change them mid-meeting, send `{"type":"hotwords","hotwords":[…]}`, but only when `ready.options.hotwords` is true (an older service treats it as an invalid control frame and ends the session). A side-by-side run of the same recording on Preview (2026-12-22) spelled names and terms correctly with hotwords and gave the same speakers and finals as without them. Hotwords are also passed to the summary model.
- **After a segment ends.** `segment` says only who spoke when; it carries no text. When it arrives, drop the segment's `partial` text and ignore any `partial` for it that arrives later; otherwise the same sentence shows twice.
- **Duplicate drafts across candidate speakers.** The service transcribes a segment once for each candidate speaker, so before the final several people often show the same interim sentence; only one keeps it, the others get an empty final. While the meeting runs, show drafts that are equal, or where one starts the other, only once, with the longest text. Put it under the person who speaks in the segment's `turns`; before there are turns, keep it under whoever it was first shown under, rather than switching as the drafts take turns being longer. Don't do this when the meeting ends or is saved. Once a segment has anyone's per-speaker text, stop showing its `partial`.
- **After a final.** Once a speaker's final for a segment has arrived (an empty final counts), ignore later interim results for it. A later final still replaces it: the service resends finals after merges and late transcription.
- **`transcript_failure`.** Withdraw that person's interim text for the segment and mark it as not recognized; the session goes on.
- **`merge`.** Merge into `keep`, which keeps its own display number.
- **Reconnecting (v2).** The start frame carries `protocol_version:2`; `ready` returns `session_id` and `resume_token` (kept in memory only, never logged). Audio goes as `{"type":"audio","seq":n,"pcm16_b64":…}` in 200 ms frames (6,400 bytes) and stays on the device until the service's `audio_ack`, up to about 5 minutes. After a drop, reconnect with backoff within the 300-second window and send `resume` with `last_event_seq`; after `resumed`, resend only audio with a seq above `audio_ack_seq`, at about twice real time, and skip replayed events by `event_seq`. Speaker ids and earlier results are kept. To finish, wait until all audio is acknowledged, then send `stop` with `last_audio_seq`; to abandon, send `cancel`. If the service rejects the v2 start (400), fall back to the earlier protocol. The service may drop the connection right after `done`; that is not a failure. Imports and pen recordings stop reading the file while reconnecting; microphone audio keeps going into the buffer. When the window passes or the buffer fills, transcription stops and the meeting is marked incomplete, to be transcribed again later.

## Web app and the earlier service

The full protocol is defined by the service documentation:
`curl -H "Authorization: Bearer <key>" https://playground.amphion.top/speaker-enroll/v1/docs` (Markdown, same version as the live service). The rest of this page covers the parts that are easiest to get wrong.

## Timeline of a meeting

1. Connect to `wss://…/v1/stream?sample_rate=16000` with the header `Authorization: Bearer <key>`. On `ready`, keep `session_id` (include it in bug reports) and `reference_ready_seconds` (the enrollment threshold, currently 2 seconds; do not hard-code it).
2. Before the first audio frame you may send `llm` (a language model) and `hotwords` (global hotwords, at most 30). `known_speakers` can be sent in several messages, also during the meeting.
3. Stream audio as binary frames: PCM s16le, mono, 16 kHz, 3200 bytes per 100 ms, **at real-time pace**. Do not accumulate a backlog and flush it in a burst; if the client falls more than about 2 seconds behind, stop sending and only keep the local recording.
4. To end, send `{"type":"stop"}` and keep reading until `profiles` and then `done` arrive; wait at most 180 seconds.

## Turning events into a transcript

- Lines are keyed by *speaker id + segment id* and ordered by `start`. **Segment ids are opaque strings** (such as `"seg-12"`): do not parse them as integers or sort by them.
- `partial`: live text not yet attributed to anyone. Show it as "listening…" and drop it once the same segment has a result.
- `segment`: a preliminary speaker turn (the only result for people who are not enrolled yet). Show it as preliminary.
- `transcript_partial`: an enrolled speaker's text for this segment **so far**; it is often rewritten as a whole. Empty `text` withdraws it. Ignore it once the segment's `transcript` has arrived.
- `transcript`: the final text. It replaces interim and preliminary results for the same segment.
- `transcript_edit`: a language-model correction; replace the text in place.
- `plain_transcript`: the unattributed text of a whole segment. Keep it only while that segment has no per-speaker transcript yet (usually because nobody is enrolled), otherwise that speech would be lost.
- `speakers`: **always the complete list.** An id that disappears has been merged into someone else: remove its lines. The service then resends them under the remaining id.
- `speaker_merge`: move everything from the old id to the new one.
- `target_failure`: recognition failed for that person in that segment (it is not silence). You can show "this part could not be recognized" there.
- `target_progress`: the number of segments still pending after `stop`, for a "N segments left" indicator.
- `error` with `code` `gateway_closed`: the service closed the session; later audio is not processed. Keep the text you have and mark the transcript as incomplete.
- Speaker ids look like `spk_<milliseconds>_<UUID>` and are opaque. Display them as "Speaker 1, 2, 3" in order of first appearance.

## Known speakers

The clients no longer recognize people across meetings (that feature was removed on 2026-12-21). The web app only uses `known_speakers` when it reconnects mid-meeting: speakers already enrolled in this meeting are sent to the new session and mapped back to their original ids once recognized. The Android app does not send them. Service-side rules:

- `known_speakers` is a list of `{id, name, hotwords, audio}`. `audio` is a base64 WAV of clean single-speaker speech, between the enrollment threshold and 30 seconds long, for at most 20 people. **If one entry is invalid, the whole batch is rejected**, so filter locally first.
- A non-empty `speakers[].known` means a match; `known.id` is the id you supplied. A non-empty `speakers[].suspect` means a possible match; the service accepts `confirm_known` / `reject_known`, which the clients currently do not ask about.
- `profiles` after the meeting and `enrollment` events during it contain each speaker's enrollment audio.

## Privacy

Audio is sent to the service (API sessions are not stored). With a language model enabled, transcript text is sent to that model. When the web app reconnects, the voices of speakers already enrolled in this meeting are sent to the service again. Tell users all of this in the app.
