# Changelog

Versions follow `major.minor.patch`; the Android build number (versionCode) increases by 1 with every release. *Me → About* shows the version, build number and commit; include them when reporting a problem.

Entries before 0.6.0 are available in Chinese only, in [CHANGELOG.md](CHANGELOG.md).

## 0.6.3

Imported files, repeated transcriptions and recordings transferred from the recorder now use background file transcription. You can check the task status, stop the task or switch apps.

## 0.6.2

The app can recover some missing short turns and sentence endings. You can replay more quick exchanges one turn at a time. Uncertain lines are marked “[Check]” and flagged for review when generating minutes.

## 0.6.1

When the speaker transcript misses a turn, the app can recover text from consistent live results and mark it “[Check]”. Tap the line to listen or press and hold to change the speaker.

## 0.6.0

**English interface**
- The app is now available in English. Choose *System default*, *简体中文* or *English* in *Me → Language*; on Android 13 and later you can also use the system *App language* setting. Notifications, error messages, exported text and the AI PEN device page follow the choice.
- Default speaker names follow the language ("Speaker 1" / "说话人 1"). Names you have given stay as they are, and existing meetings open as before.
- In English, the built-in summary templates and generated summaries are in English, and voiceprint enrollment uses English reading sentences. Your own templates are unchanged.

**Mainland China and International services**
- When connecting to the transcription service, pick a region first: Mainland China (fourhz.cn) or International (fourhz.ai). Each region keeps its own API key, so switching does not remove the other region's key. The voiceprint recognition list is also kept per region.
- After upgrading, your existing key is kept under Mainland China; a changed address is kept as *Self-hosted*. Meetings are not affected.
- On a new install the region defaults to Mainland China when the phone language is Chinese, and to International otherwise. The service can't be changed while a meeting or import is running.
- The web app offers the same choice in *Me → Service and keys* and now connects to the production Mainland China service by default (it used to default to the preview service, so enter a production key).

## 0.5.0

- Connects to the production transcription service by default.
- Voiceprints: when naming a speaker you can save them to the voiceprint library from this meeting's audio; registered voiceprints are recognized automatically in later meetings (up to 8). Redesigned voiceprint library and a continuous, pausable enrollment recording.
- Multiple AI PEN recorders: waits for all saved recorders and connects whichever one you press; recordings are fetched from the recorder they were made on.
- Transcription survives network drops of up to about 5 minutes and resumes the same session.
- Steadier live text: final lines above, in-progress speech in a separate *Speaking* area.
- Search across all meetings and within a meeting; tap a result to play just that sentence.
- Removed people recognition and memory features.
- Recorder-first meeting flow for the AI PEN recorder.
