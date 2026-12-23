<div align="center">

# 4Hz Meeting

**Multi-speaker meeting transcription that tells who said what — on Android and in the browser.**

**English** · [简体中文](README.zh-CN.md)

[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84.svg)](#android-app)
[![Release](https://img.shields.io/github/v/release/amphionspace/4hz-meeting)](https://github.com/amphionspace/4hz-meeting/releases/latest)

</div>

4Hz Meeting records a meeting, separates the speakers and produces a transcript grouped by person. People who have enrolled a voiceprint show up by name. Recordings and transcripts stay on your device.

This repository contains the **clients only**: an Android app and a web app with a small local server. Speaker separation and transcription run on the hosted **4Hz multi-speaker transcription service**, which is not open source. You need an API key to use it (see [Getting an API key](#getting-an-api-key)).

## Contents

- [Highlights](#highlights)
- [How it works](#how-it-works)
- [Quick start](#quick-start)
- [Android app](#android-app)
- [iOS app](#ios-app)
- [Web app](#web-app)
- [Configuration](#configuration)
- [Building from source](#building-from-source)
- [Project structure](#project-structure)
- [Data and privacy](#data-and-privacy)
- [Testing](#testing)
- [Troubleshooting](#troubleshooting)
- [Documentation](#documentation)
- [Contributing](#contributing)
- [License](#license)

## Highlights

- **Transcripts by speaker.** Once someone has spoken about 2 seconds of clear speech, their words appear under their own label. Each sentence belongs to exactly one person.
- **Voiceprints.** Enroll regular attendees once; after that they are shown by name in every meeting as soon as they speak. Naming a speaker in a meeting can add them to the library in the same step.
- **Any microphone.** Phone microphone, USB recorders and lavalier mics, wired or Bluetooth headsets, or the AI PEN Bluetooth recorder.
- **Recorder-first meetings.** With an AI PEN recorder connected, meetings are recorded on the recorder and fetched and transcribed automatically when they end.
- **Find what was said.** Search across every meeting, jump to the sentence and play exactly that part of the recording.
- **Import recordings.** Existing audio files (m4a, mp3, wav, …) go through the same pipeline.
- **Summaries with your own model.** Generate minutes, action items or briefs with any OpenAI-compatible model you configure, from built-in or custom templates.
- **Local-first.** Audio and transcripts are stored on the device. Keys are encrypted with Android Keystore or kept by the local server, never in the web page.

## How it works

```
 Audio source                 Client                                       Transcription service (hosted)
┌────────────────────┐ PCM  ┌──────────────────────────────────────┐  WebSocket  ┌────────────────────────┐
│ Phone microphone   │16 kHz│ Android app (connects directly)      │ ── audio ─▶ │ Speaker separation,    │
│ USB / Bluetooth mic│ ───▶ │   or                                 │             │ voiceprint matching,   │
│ AI PEN recorder    │      │ Browser ─▶ local server (holds key)  │ ◀─ events ─ │ per-speaker transcripts│
│ Imported file      │      └──────────────────────────────────────┘             └────────────────────────┘
└────────────────────┘                     │
                                           ▼
                 Live transcript by speaker → saved recording, transcript and summary
```

1. **Start.** The client opens a streaming session. Voiceprints on the recognition list are matched on the server.
2. **During the meeting.** Audio is streamed in real time in small frames (200 ms in the Android app, 100 ms in the web app). The service sends back unattributed live text, preliminary speaker turns, and final per-speaker transcripts once each person is enrolled (about 2 seconds of speech).
3. **End.** The client sends `stop` and waits for the last sentences (up to 3 minutes; you can skip the wait). The recording and transcript are saved locally.
4. **Afterwards.** If automatic summaries are on, a summary is generated with your default template and model.

Protocol details for client developers: [docs/protocol.md](docs/protocol.md).

## Quick start

| | Android app | Web app |
|---|---|---|
| Best for | Meetings in the room, external recorders, recording with the screen locked | Meetings at your computer, reviewing transcripts |
| How it runs | Install the APK; it talks to the service directly | Run a small Python server locally, open it in Chrome or Edge |
| Where the key lives | On the phone, encrypted with Android Keystore | On the computer, in `~/.4hz-meeting/keys/` |
| Audio input | Phone mic, USB devices, wired/Bluetooth headsets, AI PEN | Any microphone the computer recognizes |

**Android:** download the latest APK from [Releases](https://github.com/amphionspace/4hz-meeting/releases/latest), install it, enter your API key and tap **Start meeting**.

**Web:**

```bash
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python server/server.py        # then open http://127.0.0.1:18765/
```

## Android app

Requires Android 8.0 or later. The app UI is in Chinese.

### Install

- Copy the APK to the phone and open it. Allow installation from this source when asked.
- Or install from a computer with USB debugging enabled: `adb install -r 4Hz-meeting-x.y.z.apk`. Some vendors (vivo, OPPO, Xiaomi, …) show a confirmation on the phone; unlock it and confirm.
- When a new version is available the home screen tells you. Install it over the old one; meetings are kept. Versions 0.3.1 and earlier were signed with a debug certificate and must be uninstalled before upgrading.

### First run

1. Open the app, read the privacy note and enter your **API key** on the *Connect* screen. The service address rarely needs changing.
2. Tap **Test and save**.
3. Allow the microphone and notification permissions when asked. Without notifications you cannot see recording progress while the screen is locked.

### Recording a meeting

1. Tap **Start meeting**. The bar above the button says what will record: the phone or the AI PEN recorder.
2. Labels *Speaker 1, 2, …* appear as each person is enrolled. You can rename a speaker for this meeting, or merge two labels that are the same person.
3. Switch between **Conversation** (everything in time order) and **By person** (one page per person in portrait, one column per person in landscape). Speech that could not be attributed is kept under *Unconfirmed speaker*.
4. **Speaking now.** The panel under the transcript shows the sentence still being spoken. Words appear as they are recognised, marked *Recognising* without a speaker. When the sentence is final it moves into the transcript with its speaker. Drafts the service withdraws fade out and are not kept.
5. **Losing the network.** Recording continues and the screen says it is reconnecting. Once back online, transcription resumes from where it stopped, with no lost words and the same speaker numbers. After about 5 minutes offline, transcription stops but recording continues; use **Re-transcribe** in the meeting details afterwards.
6. Recording continues with the screen locked or the app in the background; the notification shows the duration and has a stop button.
7. Tap **End**. The last sentences are processed, then the meeting is saved and opened. If you end while offline, the app finishes the transcript once the network is back.

### Audio input devices

Connect a USB recorder, lavalier mic or headset, then choose it in *Me → Recording → Input device*. The choice is remembered. If the device disconnects mid-meeting, recording falls back to the phone microphone without a gap and switches back when it reconnects. Bluetooth headsets use the call audio path, so quality is lower than USB.

### AI PEN Bluetooth recorder

Supports recorders that speak the AI PEN protocol (tested with firmware 1.2.5).

1. **Pair once.** Press the recorder's button to wake it, open *Me → Devices → Search*, allow the nearby-devices permission and connect. From then on the app waits for the recorder in the background: press its button and it reconnects within about a second.
2. **Start a meeting.** With the recorder connected, **Start meeting** records on the recorder. The meeting screen shows the recorder's timer and level, with pause, resume and end. If the recorder is asleep, the app asks you to press its button and starts as soon as it connects.
3. **End.** The recording is fetched over Bluetooth and transcribed automatically. The home screen shows progress (waiting, fetching, transcribing, failed with retry). Files are never deleted from the recorder.
4. **Recordings made with the button.** Recordings started on the recorder itself are fetched and transcribed automatically the next time it connects. Turn this off in *Devices → Device settings → Auto-transcribe button recordings*. Recordings already on the recorder when it was first paired are not transcribed automatically; download them from the device page if you need them.
5. The recorder sleeps after about 5 minutes without activity. If it walks out of range during a meeting, it keeps recording; you can end the meeting anyway and the app stops and fetches the recording when it reconnects.

**Several recorders**

- A phone can save several recorders but is connected to one at a time. In the background the app waits for all saved recorders at once: press any recorder's button and that one connects. To pick one, tap **Connect** next to it under *Devices → My devices*.
- A recorder meeting belongs to the recorder it started on. During the meeting the app only controls and fetches from that recorder, and waits only for it. If another recorder is connected instead, the meeting screen asks you to press the meeting recorder's button.
- Each queued recording remembers which recorder it is on and is fetched only from that one. While that recorder is away, the home screen asks you to press its button instead of reporting a failure. Files with the same name on different recorders are kept apart.
- Removing a recorder also drops its recordings that were not fetched yet (anything already on the phone is still transcribed), and the app keeps waiting for the remaining recorders.

**One recorder, several phones.** A recorder connects to one phone at a time; the system decides which one gets it first. Each phone keeps its own record of what it has fetched, so both phones fetch and transcribe the same button recording. To let only one phone handle them, turn off *Auto-transcribe button recordings* on the other phone, or remove the recorder there.
The device page is shared with the web app (`web/device/`). In Chrome with Web Bluetooth (HTTPS or localhost) you can connect a recorder from *Settings → Devices*, download recordings and import them.

### Voiceprints

With the service connected, open *Me → Voiceprints* and record three short single-speaker clips, or import about 18 seconds of clean speech. You can also long-press a line in a meeting's detail page, rename the speaker and tick **Also save to voiceprint library**; the app enrolls them from about 18 seconds of their speech in that meeting and asks for more if there is not enough. **Get the person's consent first:** the service stores the name and enrollment audio under your API key.

New voiceprints join the recognition list automatically and are matched in every later meeting and import, up to 8 people. Use the switch next to each person in *Voiceprints*, or **Voiceprint ID** on the home screen, to change the list. The list is stored on the device and cleared when you switch service or key.

### Finding and replaying what was said

- **Search all meetings:** tap the search icon on the home screen. Matching ignores case and full-width/half-width differences. Results show the meeting, speaker, time and a snippet; tap one to open the meeting at that sentence and play only that sentence.
- **Search within a meeting:** tap the search icon on the detail page, step through matches, and tap **Play this sentence**.
- **Replay:** tap any sentence to play from there. Long-press a sentence to play only that sentence, copy it, assign it to another speaker or rename the speaker.
- **Re-transcribe** a meeting whose transcript is incomplete, and **export** the transcript as text.

### Importing recordings

Tap **Import recording** and pick an audio file (up to 3 hours per file on the preview service). You can rename the meeting and request a summary when it finishes. Files are transcribed at real-time speed, so a 30-minute file takes about 30 minutes. You can leave the progress screen; progress stays in the notification.

### Summaries

Summaries are generated by a large language model **you** configure; the app calls it directly and the transcription service is not involved.

1. **Add a model** in *Me → Models*. Pick a provider preset (DeepSeek, Qwen, Kimi, GLM, Doubao, SiliconFlow, OpenAI, OpenRouter) and enter its key, or choose *Custom* for a relay or self-hosted OpenAI-compatible endpoint. Common address mistakes are corrected automatically, and the model list can be fetched from the endpoint. Tap **Test** before saving.
2. **Hotwords** you set in *Me → Recording* are used by the transcription service and also passed to the model, so names and terms are spelled correctly.
3. **Templates:** four built-in templates (minutes, action items, brief, customer call) plus your own. Write the sections you want as `## Heading`; the meeting title, time, speakers and full transcript are appended automatically.
4. **Automatic summaries** run after every saved meeting, including imports. You can also generate more summaries from the detail page with any template and model.

Long meetings are summarized in chunks and then merged. Errors explain the cause (invalid key, wrong model name, timeout) and offer a retry.

## iOS app

A native SwiftUI app in [`ios/`](ios/) (iPhone, iOS 17+). It uses the same realtime protocol, voiceprint library and summary templates as Android, and stores meetings only on the device.

Included: recording with live transcription, importing audio files, meeting list and detail, search inside a meeting and across meetings with single-sentence playback, naming speakers and saving them to the voiceprint library, voiceprint management and enrollment, summaries, hotwords. Not included: the AI PEN Bluetooth recorder.

Keys are stored in the iOS Keychain (this device only, not in backups). Recording continues while the screen is locked; an import pauses when the app goes to the background and resumes the same session when you come back within about five minutes.

### Building

Requires Xcode 26 or later. No third-party dependencies.

```bash
cd ios
cp Config/Signing.xcconfig.example Config/Signing.xcconfig   # set DEVELOPMENT_TEAM; this file is git-ignored
open FourHzMeeting.xcodeproj
```

Run the unit tests on a simulator:

```bash
xcodebuild test -project FourHzMeeting.xcodeproj -scheme FourHzMeeting \
  -destination 'platform=iOS Simulator,name=iPhone 17 Pro' CODE_SIGNING_ALLOWED=NO
```

Version, build number and the default service host are in `ios/Config/Base.xcconfig` (`MEETING_VERSION`, `MEETING_BUILD`, `MEETING_HOST`). Increase `MEETING_BUILD` for every upload to App Store Connect. The bundle identifier is `ai.fourhz.Openday`; a fork should use its own.

## Web app

Requires Python 3.10+ and Chrome or Edge.

```bash
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python server/server.py        # then open http://127.0.0.1:18765/
```

Enter your API key in *Me → Service and keys*. It is stored on the computer in `~/.4hz-meeting/keys/`, never in the browser.

**Why a local server?** Browser WebSockets cannot send an authorization header, so putting the key in the page would expose it to anyone who opens the page. The local server keeps the key and relays audio to the service. It listens on `127.0.0.1` only and checks the Host and Origin headers.

The web app offers the same core flow: record, import, browse past meetings, merge speaker labels, reassign sentences, and recognize names with your own model.

## Configuration

### Service environments

| Environment | Streaming address |
|---|---|
| Preview | `wss://solution.preview.fourhz.cn/v1/multi-speaker-separation/realtime` |
| Test | `wss://solution.test.fourhz.cn/v1/multi-speaker-separation/realtime` |
| Production (Android default) | `wss://solution.fourhz.cn/v1/multi-speaker-separation/realtime` |

Each environment issues its own keys. On Android, change the address in *Me → Transcription service → Change address*; voiceprints follow the service, existing meetings are kept.

### Web server environment variables

| Variable | Purpose | Default |
|---|---|---|
| `FOURHZ_STREAM_KEY` | API key for the transcription service | — |
| `FOURHZ_STREAM_URL` | Streaming address | `wss://playground.amphion.top/speaker-enroll/v1/stream?sample_rate=16000` |
| `FOURHZ_PORT` | Local port | `18765` |
| `FOURHZ_SETTINGS_DIR` | Directory for settings and keys | `~/.4hz-meeting` |

To use the Solution service from the web app, set `FOURHZ_STREAM_URL` to one of the addresses above. Keys saved in the page are kept per address; if you pass a key through the environment, set the address with it.

## Building from source

### Android

Requires JDK 17+ and the Android SDK (compileSdk 36, build-tools 36.0.0). `gradlew` downloads Gradle.

```bash
cd android
echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties   # your SDK location
./gradlew testDebugUnitTest            # unit tests, including replays of real event streams
./gradlew assembleRelease              # app/build/outputs/apk/release/app-release.apk
```

> Some Gradle/aapt versions fail when the project path contains non-ASCII characters. Copy the whole repository to an ASCII path if that happens (the build reads `web/device/` and `CHANGELOG.md` from the repository root).

Build properties (`-Pname=value` or `~/.gradle/gradle.properties`):

| Property | Purpose | Default |
|---|---|---|
| `meeting.ENV` | `preview`, `test` or `production` | `production` |
| `meeting.STREAM_URL` | Default service address (users can still change it) | Hosted service |
| `meeting.KEYSTORE` | Release keystore path | Debug certificate (for local testing only) |
| `meeting.KEYSTORE_PASSWORD` / `meeting.KEY_ALIAS` / `meeting.KEY_PASSWORD` | Keystore password, alias, key password | — |
| `meeting.GIT_SHA` | Commit shown in *About* when building outside a git checkout | `git rev-parse` |

The debug build also contains a simulated AI PEN recorder for testing without hardware; see [docs/device-architecture.md](docs/device-architecture.md). It is not included in release builds.

### Signing and releasing

Sign every public build with the same release key. Users cannot upgrade across signatures without uninstalling, which deletes their meetings.

```bash
keytool -genkeypair -v -keystore meeting-release.jks -alias meeting \
        -keyalg RSA -keysize 2048 -validity 10000

./gradlew assembleRelease \
  -Pmeeting.KEYSTORE=/absolute/path/meeting-release.jks \
  -Pmeeting.KEYSTORE_PASSWORD=*** -Pmeeting.KEY_ALIAS=meeting -Pmeeting.KEY_PASSWORD=***
```

Never commit the keystore or its passwords. If the key is lost, the package name can no longer receive updates.

To release a version:

1. Bump `versionCode` (by 1) and `versionName` in `android/app/build.gradle.kts`, and describe the changes in [CHANGELOG.md](CHANGELOG.md). The changelog is bundled and shown in *Me → About → What's new*.
2. Commit, then build. The commit and build time are shown in *About*.
3. Publish a GitHub release tagged `vX.Y.Z` with the APK attached and mark it **Latest**. *Check for updates* reads the latest published release; drafts and pre-releases are ignored.

When reporting a problem, use *Me → About → Copy version info*; it includes version, build number, commit, build time, OS and device model.

### Rebranding

| What | Where |
|---|---|
| App name | `android/app/src/main/res/values/strings.xml` |
| Package name | `applicationId` in `android/app/build.gradle.kts` (a new package is a different app) |
| Icon | `android/app/src/main/res/mipmap-*`, `drawable/` |

## Project structure

```
4hz-meeting/
├── android/                    Android app (Kotlin, Jetpack Compose)
│   └── app/src/
│       ├── main/java/ai/fourhz/meeting/
│       │   ├── audio/          Microphone capture, input devices, file decoding and resampling
│       │   ├── stream/         WebSocket client and the event reducer (events → UI state)
│       │   ├── service/        Foreground services, meeting flow, recorder meetings and sync
│       │   ├── device/         Recorder-independent device layer; device/aipen/ implements AI PEN
│       │   ├── data/           Settings (encrypted keys), meeting storage, voiceprints, transcript search
│       │   ├── summary/        Models, templates, prompts, OpenAI-compatible client, background jobs
│       │   └── ui/             Screens: meetings, live meeting, detail, search, settings, devices
│       ├── debug/              Simulated recorder and test hooks (debug builds only)
│       └── test/               Unit tests and recorded event-stream replays
├── web/                        Web client (plain JavaScript, no build step)
│   ├── transcription/          Event handling (same rules as the Android reducer)
│   ├── recording/ settings/ core/ styles/
│   └── device/                 Device page shared with the Android app
├── server/                     Local server for the web app (Python)
├── tests/                      Server unit tests and browser tests (Playwright)
└── docs/                       Protocol and design notes
```

## Data and privacy

| Data | Where it goes |
|---|---|
| Meeting audio | Streamed to the transcription service you configure; API sessions are not stored on the server |
| Voiceprints (name, enrollment audio) | Stored on the service under your API key, after the person consents; matched only for people on the recognition list |
| Summaries | The meeting title, speakers, transcript and your hotwords are sent from the device to the model you chose; the summary is stored locally |
| Name recognition (web) | With a model configured, transcript text is sent to it to recognize names from introductions |
| Recordings and transcripts | Local only: IndexedDB in the browser; app-private storage on Android, excluded from system backup |
| AI PEN recordings | Stay on the recorder; copies fetched for transcription are deleted after import |

## Testing

```bash
.venv/bin/python tests/run_server_tests.py        # local server
.venv/bin/python tests/run_web_tests.py           # browser tests (requires Playwright)
cd android && ./gradlew testDebugUnitTest         # Android
```

## Troubleshooting

| Symptom | What to do |
|---|---|
| No per-speaker text appears | Each person needs about 2 seconds of clear speech. Noise and overlapping speech make it slower. |
| "Invalid API key" | Re-enter the key in settings. The recording is saved; re-transcribe it from the detail page. |
| "Network dropped, reconnecting" | Nothing to do. Recording continues; once the network is back (within about 5 minutes) the app rejoins the same session, sends the missed audio and keeps the same speaker numbers. |
| "Network down too long, transcription stopped" or "Transcription interrupted" | The recording continues and is saved; re-transcribe afterwards from the detail page. |
| Summary says the address or model is wrong | The address should end at `/v1` (without `/chat/completions`); use the model name from the provider's docs. |
| My USB recorder is not listed | It must be a USB audio device (it works as a microphone on a computer), connected with a data-capable USB-C cable or OTG adapter. |
| The AI PEN recorder does not connect | Press its button to wake it and keep it near the phone. It can only be connected to one phone at a time. |
| `adb install` fails with `INSTALL_FAILED_ABORTED: User rejected permissions` | Unlock the phone and confirm the installation on screen. |
| Cannot install over the old version | The signatures differ. Uninstall the old version first (its local data will be lost). |

## Documentation

| Document | Contents |
|---|---|
| [docs/protocol.md](docs/protocol.md) | What a client must get right about the transcription service protocol |
| [CHANGELOG.md](CHANGELOG.md) | Release notes (Chinese) |
| [android/README.md](android/README.md) | Android development notes (Chinese) |
| [docs/device-architecture.md](docs/device-architecture.md) | Device layer, AI PEN protocol findings, simulated recorder (Chinese) |
| [docs/android-design.md](docs/android-design.md) | Android interaction design (Chinese) |

## Getting an API key

The transcription service is hosted by Amphion. To request a key, open an issue describing your use case or contact the maintainers. Never put keys in code, commits or web pages.

## Contributing

Issues and pull requests are welcome, in English or Chinese.

- For bugs, include the version info from *Me → About → Copy version info* and steps to reproduce.
- Keep changes focused and run the relevant tests above before opening a pull request.
- Client behavior that depends on service events should follow [docs/protocol.md](docs/protocol.md) and stay consistent between the Android reducer and the web transcriber.

## License

[Apache-2.0](LICENSE)
