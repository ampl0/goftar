# Architecture

Goftar is a plain-View Android app with one native library. There is no AndroidX,
no Compose, no Kotlin, no dependency injection framework — the whole app is
~20 Java files and a `libtinyasr_jni.so`. That is deliberate: a keyboard must
start fast, and a recogniser must not fight a runtime for memory.

```
┌────────────────────────── UI (plain Activities) ──────────────────────────┐
│ MainActivity            JobActivity              VoiceIme (IME)           │
│ models, queue, exports  transcript + captions    sheet + InputConnection  │
└───────┬──────────────────────┬──────────────────────────┬─────────────────┘
        │ JobStore/JobEvents   │ JobStore                 │ TinyAsr (JNI)
        ▼                      ▼                          ▼
┌──────────────────┐   ┌───────────────────┐      ┌──────────────────────┐
│ TranscribeService│   │ ExportFiles       │      │ tinyasr engine       │
│ foreground queue │──▶│ Captions          │      │ (libtinyasr_jni.so)  │
└───────┬──────────┘   └───────────────────┘      └──────────────────────┘
        │ AudioDecoder → Segmenter → SegmentTranscriber
        ▼
  app-private files: audio.pcm, segments.json, words.jsonl, job.json
```

## Files and their one job

| File | Responsibility |
|---|---|
| `AudioDecoder` | Streams any `MediaExtractor`-readable audio/video to 16 kHz mono PCM16 on disk. Writes `.part`, renames on success. |
| `Segmenter` | Cuts the PCM at silences into windows (24 s fast / 18 s accurate). Saves the cut plan so a resumed job reuses it. |
| `SegmentTranscriber` | Feeds one window at a time to the engine, appends words, reports progress, checks cancellation between windows. |
| `TranscribeService` | The queue. Foreground service, wake lock, notification, one job at a time, per-segment persistence. |
| `JobStore` / `Job` | Job metadata and the word log (`words.jsonl`), plus `truncateFromSegment` for resume. |
| `Captions` | Word list → text, cues, SRT, word-level SRT, VTT, JSON. |
| `ExportFiles` | `ACTION_CREATE_DOCUMENT` writes, MIME types, file names. |
| `VoiceIme` | `InputMethodService`: mic capture, engine session, composing text, corrections, field safety. |
| `TinyAsrRecognitionService` | `RecognitionService` so apps using `SpeechRecognizer` can pick Goftar. |
| `TinyAsr` | The JNI surface. One method per C entry point. |
| `ModelStore` | The model directory, import, download adoption, validation, log. |
| `ModelCatalog` / `ModelDownloader` | The remote pack list and a verified HTTPS download. |
| `PostProcess` | Spoken punctuation, user vocabulary, sentence capitalization. |
| `Prefs` | Every persisted key in one place. |

## The engine contract

```java
long models = TinyAsr.nativeLoadPaths(packPath, vadPath, 0);   // 0 = failure
long session = TinyAsr.nativeSessionNew(models, "fa,en", "fa", beam);
String events = TinyAsr.nativeSessionPush(session, pcmFloat, n); // JSON array
String tail   = TinyAsr.nativeSessionFinish(session);
TinyAsr.nativeSessionFree(session);
```

Rules that the code is built around:

1. **One thread per models object.** Every call for a `models` handle comes from
   the same thread while a session exists. The queue uses its worker thread; the
   IME uses a dedicated `HandlerThread`; `MainActivity`'s live preview uses its own.
2. **Push in bounded chunks.** `pending` in `VoiceIme` drops audio rather than
   letting recognition fall behind — a backlog is worse than a lost syllable.
3. **`langs` is a CSV.** `"auto"` expands to every language in the pack
   (`TranscribeService.resolveLangs`). Pinning one language is both faster and
   more accurate on short audio; two languages is what mixed speech needs.
4. **`beam`**: 1 is greedy (fast), 4 is the default quality. Windows are 24 s and
   18 s respectively. Both are far below the size that used to OOM.

## Why the long-file path looks like this

The first version handed a whole file to the engine as one float array. Twelve
minutes of audio is ~46 M samples → ~184 MB of floats, plus the decoder's own
buffers, on a phone with `largeHeap` at best 512 MB: the process died, and with
it the transcript.

The current path never holds more than one window:

```
file → MediaCodec → PCM16 on disk (16 kHz mono)
     → Segmenter (silence-aligned cut plan)
     → one float[] window at a time → engine
     → words appended to words.jsonl
```

Consequences worth keeping: the PCM is deleted when a job finishes, the cut plan
survives restarts, and `segmentDone` makes "resume" mean "redo at most one window".

## The queue's no-fail guarantee

- `runJob` writes `segmentDone` after every window (`JobStore.save`), and words
  are appended to a log, so a kill loses at most one window.
- A job left `RUNNING` by a dead process is reset to `QUEUED` on the next start;
  `truncateFromSegment` drops the words after the last saved segment.
- `decode()` writes `audio.part` and renames it only when the decode finished, so
  a half file can never be mistaken for a decoded one.
- `OutOfMemoryError` is caught, the engine is freed, the job is marked failed
  with a precise message, and the queue continues with the next job.
- `onDestroy` flips the active job back to `QUEUED` instead of losing it.

## The keyboard

`VoiceIme` is a normal `InputMethodService` with one twist: the engine runs on
its own thread and the `InputConnection` is only ever touched on the main thread.

- `onStartInputView` → `blockedField(info)` decides whether the mic may open at
  all (password, `TYPE_NULL`, `IME_FLAG_NO_PERSONALIZED_LEARNING`).
- Partial results go through `setComposingText`; the final result is polished by
  `PostProcess` and committed, then the sheet stays open.
- `insertedChars` tracks what this sheet inserted, which is what makes *undo*
  exact instead of "delete one character and hope".
- Leaving: `switchToPreviousInputMethod()` when another IME is enabled, else
  `requestHideSelf(0)`; hardware back does the same. If the framework forgets
  the previous IME, a delayed `switchToNextInputMethod` and finally the picker
  are the fallbacks.

The voice subtype in `res/xml/method.xml` (`imeSubtypeMode="voice"`,
`supportsSwitchingToNextInputMethod="true"`) is what makes the keyboard appear in
the platform's voice-input lists. Gboard and Samsung's keyboard still ignore
third-party voice options; that is their behaviour, not a missing manifest flag.

## Flavors

| Flavor | Network | Intended for |
|---|---|---|
| `full` | `INTERNET` + catalog download | Normal users; one-tap model setup. |
| `foss` | none | Users who want the permission list itself to be the proof. |

`ModelCatalog`/`ModelDownloader` compile into both; the `foss` build shows an
instruction to import by hand because `R.bool.network_downloads` is false there.

## Pinned upstream

`app/src/main/jniLibs/arm64-v8a/libtinyasr_jni.so` is built from
[tinyasr](https://github.com/ampl0/tinyasr) plus a small JNI bridge. When you
rebuild it, record the upstream commit here:

```
tinyasr: <commit sha>
bridge: <path or commit of the JNI bridge sources>
built with: <NDK version>, arm64-v8a only
```

GPL-3.0-or-later requires that this correspondence be offered to whoever
receives the APK; keeping the bridge sources and the commit here is how.
