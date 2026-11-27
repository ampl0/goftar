# Privacy

Goftar is an offline speech recogniser and a keyboard. That combination means it
can see everything you dictate and everything you type. The whole design is
arranged so that this data has nowhere to go.

## What is stored, and where

| Data | Location | Who can read it |
|---|---|---|
| Recordings and decoded audio | App-private storage (`filesDir`), deleted as soon as the transcript is done | Only this app |
| Transcripts, word timings, queue state | App-private storage (`filesDir/jobs/...`) | Only this app |
| Model packs | App-private storage (`filesDir/tinyasr`) | Only this app |
| Settings, vocabulary, last result | `SharedPreferences` (private mode) | Only this app |
| Exports | Wherever **you** save them, via the system file picker | You and whoever you share them with |

Android backup is disabled (`android:allowBackup="false"`), so none of this is
copied to a cloud backup.

## What leaves the device

**Nothing** — with one deliberate exception in the `full` build: when you tap
**Download** on a model pack, the app performs an HTTPS GET for that file (and
for the small `model-catalog.json` that lists them). No audio, transcript,
language choice, device identifier or usage event is sent, and there is no code
path that uploads anything else.

The `foss` build does not declare `android.permission.INTERNET`, so on that build
the operating system blocks any network access by the app, whatever the code
tries to do.

## The keyboard

- The microphone opens only when you open the voice sheet, and never in a
  password field, a `TYPE_NULL` editor, or a field marked
  `IME_FLAG_NO_PERSONALIZED_LEARNING`.
- Text is inserted through the normal `InputConnection`; nothing is recorded
  from the field and nothing is logged.
- Recognised text is processed in memory and inserted. The only persistence is
  the last result shown on the app's own screen, which you can clear by deleting
  jobs or removing models.

## Permissions and why each exists

| Permission | Why |
|---|---|
| `RECORD_AUDIO` | The dictation and recording features. |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_DATA_SYNC` | Long transcriptions must survive leaving the app. |
| `POST_NOTIFICATIONS` | Queue progress and "transcript ready". |
| `WAKE_LOCK` | Keep the CPU awake while a segment is being recognised. |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Optional; only to keep very long queues alive on aggressive phones. |
| `INTERNET`, `ACCESS_NETWORK_STATE` | `full` build only: model downloads. |

## Removing your data

- **Remove models** deletes packs and the VAD file.
- Deleting a job removes its audio, words and transcript.
- Uninstalling the app removes everything it stored.
