# App Store listing (English, primary language)

Draft. Check against the current App Store Connect limits before submitting.

## Basics

| Field | Value |
|---|---|
| Name (≤30) | Open-Source all day recorder |
| Subtitle (≤30) | Who said what, and replay it |
| Category | Productivity (primary), Business (secondary) |
| Age rating | 4+ |
| Bundle ID | ai.fourhz.Openday |
| SKU | fourhz-openday-ios |
| Price | Free |

## Keywords (≤100, comma separated)

meeting,minutes,transcribe,transcription,speaker,diarization,voiceprint,recorder,notes,speech to text

## Promotional text (≤170)

Live text split by speaker while you meet. Afterwards, search a word to find who said it and when, and tap to hear the original line.

## Description

4Hz Meeting turns multi-person meetings into text separated by speaker. Recordings and transcripts stay on your phone.

- Live transcription: see what each person says as they speak. Recording continues with the screen locked.
- Import recordings: turn existing meeting audio into text by speaker.
- Find the original words: search one meeting or all meetings, then tap a line to replay just that line.
- Recognize people: name a speaker and save their voiceprint, and the app recognizes them in later meetings.
- Meeting summaries: connect your own AI model and summarize with templates such as minutes, action items and briefs, or write your own.
- Hotwords: get names, products and terms right.
- Two service regions: Mainland China and International, each with its own API key, or your own self-hosted service.

An API key from the 4Hz open platform is required.

## URLs (required)

- Privacy policy URL: **to be provided**
- Support URL: **to be provided** (the open-source repository's Issues page works for now)
- Marketing URL (optional)

## App privacy (questionnaire)

| Data type | Collected | Purpose | Linked to identity | Tracking |
|---|---|---|---|---|
| Audio data (other user content) | Yes | App functionality | No | No |

Nothing else is collected. No accounts, ads, analytics or third-party SDKs. Audio is sent to the transcription service for processing and is not stored by the service; voiceprint recordings are uploaded only when the user registers one.

## Export compliance

Uses only the system HTTPS/TLS. `ITSAppUsesNonExemptEncryption = NO` is set in Info.plist.

## Review notes (draft)

The app needs a 4Hz open platform API key to transcribe. Review key: **to be provided** (paste it in Settings → Transcription service).
Steps: paste the key → tap Start meeting → speak a few sentences → stop, then view the text split by speaker; on the meeting page, tap any line to replay it.
The microphone is used only when the user starts a meeting or registers a voiceprint. The background audio mode keeps recording while the screen is locked.

## Screenshots

At least 1 and up to 10 screenshots for the 6.9-inch iPhone (1320 × 2868). Suggested: meeting list, live text during a meeting, search and single-line replay on the meeting page, naming a speaker and saving a voiceprint, meeting summary.
