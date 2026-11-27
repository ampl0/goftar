# For an AI agent (or a person) rebuilding this

This file is the recipe: what to install, what to change, what will bite you, and
how to check that you did not break it. It assumes you are starting from this
repository.

## Environment

```bash
# JDK 17 (not 21 — AGP 8.5 in this repo is configured for 17)
# Android SDK: platform 34, build-tools 34.0.0, platform-tools
export JAVA_HOME=$HOME/tools/jdk-17
export ANDROID_HOME=$HOME/android-sdk
echo "sdk.dir=$ANDROID_HOME" > local.properties
```

No NDK is needed: `app/src/main/jniLibs/arm64-v8a/libtinyasr_jni.so` is prebuilt.
Do not add CMake — it will try to build a library whose sources are not here.

## Build and check

```bash
./gradlew --no-daemon assembleFullDebug assembleFossDebug
# verify the two flavors really differ where it matters:
aapt2 dump badging app/build/outputs/apk/full/debug/app-full-debug.apk  | grep uses-permission
aapt2 dump badging app/build/outputs/apk/foss/debug/app-foss-debug.apk  | grep uses-permission
# full must list INTERNET; foss must not.
```

## Hard rules in this codebase

1. **No AndroidX, no Kotlin, no Compose.** Plain `Activity`, `InputMethodService`,
   `LinearLayout`. Adding a dependency needs a very good reason; the app is
   supposed to start a keyboard in under a second.
2. **One thread per engine handle.** `TinyAsr` calls for one `models` object must
   come from one thread while a session is open. The queue, the IME and the live
   preview each own a thread; do not share.
3. **Never load models twice at once.** A second copy is what gets the process
   killed on a low-memory phone. `MainActivity.loadLangs` refuses to load while a
   job is active, for exactly this reason.
4. **Strings are XML resources, and apostrophes must be escaped** (`\'`).
   aapt2's error message for forgetting this is misleadingly about "unicode
   escape sequences".
5. **RTL**: use `start`/`end`, never `left`/`right`, in new layouts.
6. **The queue must stay no-fail**: any new step that can throw has to leave
   `job.segmentDone` intact and let the job be resumed.

## Common tasks

### Add a language picker value / a new pack
Edit `model-catalog.json` (see `docs/MODELS.md`), then the app needs no change —
`MainActivity.showCatalog` renders whatever the catalog lists.

### Point the app at your own repository
Two places:
- `app/src/main/java/dev/goftar/app/ModelCatalog.java` → `REPO`
- `model-catalog.json` → the `url` fields

Or leave the code alone and set the catalog URL in the app's settings.

### Rebuild the native library
Build the JNI bridge against tinyasr's C API for `arm64-v8a`, copy the `.so` into
`app/src/main/jniLibs/arm64-v8a/`, and record the upstream commit in
`docs/ARCHITECTURE.md` (GPL source offer).

### Add a caption format
Implement it in `Captions` next to `srt()`/`vtt()`, add a constant and the MIME
type in `ExportFiles`, a button id in `activity_main.xml` + `activity_job.xml`,
and wire it in both activities. Word timings are the single source of truth — do
not re-derive text from audio.

### Change the IME behaviour
Everything is in `VoiceIme`. The invariants: engine calls on `engine` thread;
`InputConnection` only on the main thread; `blockedField()` checked before
starting the mic; `insertedChars` updated whenever text is inserted so undo stays
exact.

## Verifying without a device

Available, and worth running:

```bash
aapt2 dump badging   app-full-debug.apk      # package, version, permissions, label
aapt2 dump xmltree   app-full-debug.apk --file res/xml/method.xml
aapt2 dump resources app-full-debug.apk | grep -A2 "ime_voice_subtype"
unzip -l app-full-debug.apk | grep -E "lib/|mipmap|layout"
```

Not available in a headless container: microphone, engine, IME behaviour,
rendering. Do not claim those work. Use `docs/TESTING.md` on a real phone and
report what was actually exercised.

## Style

Match the existing files: javadoc on classes explaining *why*, comments only
where the code cannot say it, helper methods that keep activities readable, and
no dead code left behind "for later".
