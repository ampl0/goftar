# Goftar — گفتار

**Offline speech to text, SRT/VTT captions, and a voice keyboard for Android.**
Everything runs on the phone: audio is decoded, segmented and recognised locally, and the transcript never leaves the device.

<p align="center">
  <a href="https://github.com/ampl0/goftar/releases/download/v4.1.1/goftar-bundled-v4.1.apk">
    <img src="https://img.shields.io/badge/%E2%AC%87%20Download-APK%20v4.1.1-2ea44f?style=for-the-badge&logo=android&logoColor=white" alt="Download the Goftar APK">
  </a>
</p>

<p align="center">
  <img src="docs/assets/logo.svg" width="96" alt="Goftar logo">
</p>

## Demo

<p align="center">
  <a href="docs/assets/goftar-demo.mp4">
    <img src="docs/assets/goftar-demo-poster.jpg" width="320" alt="Goftar voice keyboard demo — tap to play the video">
  </a>
  <br>
  <a href="docs/assets/goftar-demo.mp4"><b>▶ Watch the demo (43 s, MP4)</b></a>
</p>

> **Thank you** to the [Persian TTS Telegram channel](https://t.me/persian_tts)
> for [their post](https://t.me/persian_tts/29) that produced this demo video.
>
> 🙏 ممنون از کانال تلگرام [Persian TTS](https://t.me/persian_tts) بابت
> [این پست](https://t.me/persian_tts/29) که این ویدیو را ساخت.

---

## Download

**Android 6.0 (API 23)+ · arm64-v8a · no account, no cloud.** Latest app release:
[v4.1.1](https://github.com/ampl0/goftar/releases/tag/v4.1.1).

| Build | Direct download | Size | What you get |
|---|---|---|---|
| **Bundled** — recommended | [**goftar-bundled-v4.1.apk**](https://github.com/ampl0/goftar/releases/download/v4.1.1/goftar-bundled-v4.1.apk) | 36.3 MB | Persian pack + voice activity detector **inside the APK**; works the moment it is installed, no download, no `INTERNET` permission |
| Full | [goftar-full-v4.1.apk](https://github.com/ampl0/goftar/releases/download/v4.1.1/goftar-full-v4.1.apk) | 1.1 MB | small APK, downloads model packs from the in-app catalog |
| FOSS | [goftar-foss-v4.1.apk](https://github.com/ampl0/goftar/releases/download/v4.1.1/goftar-foss-v4.1.apk) | 1.1 MB | no `INTERNET` permission at all; import models by hand |

Verify a download against [`SHA256SUMS.txt`](https://github.com/ampl0/goftar/releases/download/v4.1.1/SHA256SUMS.txt).
These builds are debug-signed previews until a release keystore is configured —
see [docs/REPO_SETUP.md](docs/REPO_SETUP.md).

`Goftar` (Persian for *speech*) is a small, dependency-light Android app built on
[tinyasr](https://github.com/ampl0/tinyasr) and its streaming API. It does three
things:

| | |
|---|---|
| **Long recordings** | Hours of audio or video, decoded to disk in a stream and cut into silence-aligned windows. No 12-minute memory cliff. |
| **Captions** | SRT, word-level SRT, VTT and timestamped JSON, all from the engine's own word timings. |
| **Voice keyboard** | A Google-style dictation IME that types into any app, in the phone's language, with punctuation and hands-free mode. |

Status: **pre-release (4.1)**. The code compiles, both flavors build, and the
resource/permission surface is audited in CI. It has **not** been exercised on a
physical device in this repository's development environment — see
[docs/TESTING.md](docs/TESTING.md) for the exact checklist and what is still
unverified.

---

## Features

### Transcription queue
- Foreground service queue that survives leaving the app, screen-off and process death.
- Progress in the notification, per-segment checkpoints, resume instead of restart.
- Measured realtime factor shown per job (`x RTF`) — no invented speed numbers.
- Share target: pick Goftar from any app's share sheet, or open an audio/video file with it.

### Captions you can check
- SRT, word-level SRT, WebVTT, JSON, plain text.
- **Caption review**: every caption line plays the original audio from that timestamp, so fixing a name takes one tap.

### Voice keyboard
- Opens listening, streams words into the focused field as composing text.
- Stays open after you stop, like Google's sheet; the arrow hands the screen back to your previous keyboard.
- Spoken punctuation and commands in English and Persian (`comma`, `new line`, `ویرگول`, `خط جدید`).
- Undo the last insertion, delete the last word, or switch on hands-free continuous dictation.
- Bilingual decoding: the language you pinned plus the phone's own language, for sentences that mix Persian and English.
- Never opens the microphone in password or "do not learn" fields.
- Persian and English UI, following the system language, fully RTL-aware.

### Models
- **Download** packs from GitHub Releases with the in-app catalog (size + SHA-256 checked before install), or **import** a `.tzf` by hand. The catalog includes [**Shenava Rizeh v1.5**](https://github.com/ampl0/goftar/releases/tag/models-v1), a fine-tuned Persian + English pack (34 MB) — see [Credits](#credits-and-licence).
- Three builds: `bundled` (Persian pack inside the APK, zero setup), `full` (catalog + download) and `foss` (no `INTERNET` permission at all).

---

## Install

Goftar needs **arm64-v8a** and **Android 6.0 (API 23)** or newer. The **bundled**
build already contains a model pack; `full` and `foss` need one.

1. Download an APK from [Download](#download) above (or from the
   [latest release](https://github.com/ampl0/goftar/releases/latest)) and open it
   on the phone. Pick **bundled** if you just want it to work — the Persian pack
   and the voice activity detector are already inside it.
2. Open the app. On **bundled** the Persian pack is already selected — skip to
   step 3. On `full`, use **Download model packs**; on `foss`, **Import models**.
3. **Voice keyboard**: tap *Enable keyboard*, enable "Goftar voice keyboard",
   then *Switch keyboard* and pick it. Try it in the test field on the same screen.

`full` uses the network for exactly one thing: fetching model files from the
project's releases. No audio, transcript, or usage data is ever uploaded.

---

## Build

Requirements: JDK 17, Android SDK platform 34 + build-tools 34.0.0. No NDK —
`libtinyasr_jni.so` is prebuilt and committed under `app/src/main/jniLibs`.

```bash
echo "sdk.dir=$HOME/android-sdk" > local.properties
./gradlew assembleFullDebug     # network-enabled build
./gradlew assembleFossDebug     # no INTERNET permission
```

Release APKs are built by [.github/workflows/release.yml](.github/workflows/release.yml)
on a tag, signed with a keystore supplied through secrets (see
[docs/REPO_SETUP.md](docs/REPO_SETUP.md)).

---

## Documentation

| Document | What is in it |
|---|---|
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | How decoding, segmentation, the queue and the IME fit together, and why. |
| [docs/MODELS.md](docs/MODELS.md) | Model packs, the catalog format, publishing a release, checksums. |
| [docs/PROCESS.md](docs/PROCESS.md) | The design decisions and the dead ends behind this code, in order. |
| [docs/AGENTS.md](docs/AGENTS.md) | A reproducible recipe for an AI agent (or a person) to rebuild or extend this project. |
| [docs/TESTING.md](docs/TESTING.md) | The device test checklist and what is currently unverified. |
| [docs/REPO_SETUP.md](docs/REPO_SETUP.md) | Rename, sign, publish, and set the repo topics. |

---

## Privacy

- No account, no analytics, no telemetry.
- Audio and text stay in the app's private storage; exports are the only way out, and you choose the file.
- The `foss` build has **no network permission**, which is verifiable from the APK itself:

```bash
aapt2 dump badging app-foss-release.apk | grep uses-permission
```

See [PRIVACY.md](PRIVACY.md).

---

## Keywords

offline speech to text · offline dictation · Android voice keyboard · speech to text keyboard ·
Persian speech recognition · Farsi dictation · گفتار · تبدیل گفتار به متن آفلاین ·
subtitle generator · SRT generator · word-level captions · Whisper alternative ·
local transcription · tinyasr · private ASR · on-device inference · FUTO alternative ·
Gboard voice alternative · AVX-free ARM64 ASR

---

## Credits and licence

- Engine: [tinyasr](https://github.com/ampl0/tinyasr) (GPL-3.0-or-later), the JNI bridge and prebuilt `libtinyasr_jni.so`.
- Persian model pack: [**Shenava Rizeh v1.5**](https://huggingface.co/Reza2kn/Shenava-Rizeh-v1.5) by [Reza2kn](https://huggingface.co/Reza2kn) (GPL-3.0-or-later) — a 60M-parameter Zipformer2 fine-tune of tinyasr's `en-fa` model over ~149 hours of teacher-verified Persian speech. Published as the [`models-v1`](https://github.com/ampl0/goftar/releases/tag/models-v1) release.
- Voice activity detection: [Silero VAD](https://github.com/snakers4/silero-vad) (MIT).
- This app: **GPL-3.0-or-later**, see [LICENSE](LICENSE).

Because Goftar ships a GPL binary (`libtinyasr_jni.so`), the app as a whole is
GPL-3.0-or-later. The corresponding source for the library is the pinned upstream
commit recorded in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).
