# How this code came to exist

A record of the decisions, including the ones that were wrong first — because
the reasoning is usually more valuable than the diff.

## 1. Start from the engine, not the app

tinyasr exposes a streaming API (`sessionNew` / `push` / `finish`) and a
whole-file API. The whole-file API is simpler, and it is the one that fails:
a 12-minute file is ~184 MB of floats, the decoder needs its own buffers, and
the process is killed. The first real design decision was therefore **stream**.

## 2. Decode to disk, once

MediaCodec can decode to PCM, but the container/extractor work is fiddly and
device-dependent. Writing the PCM to a private file and treating that as the
canonical input means:

- memory stays bounded no matter the length;
- a resumed job does not decode again;
- the segmenter can `RandomAccessFile`-seek to an offset.

The cost is temporary disk space, which the app deletes the moment the words are
written. That trade is what makes "hours of audio" true rather than aspirational.

## 3. Silence-aligned windows, not fixed chunks

Fixed 30 s cuts slice words in half and the engine hallucinates the remains.
The segmenter finds low-energy regions and cuts there, with a hard maximum
window. Fast mode uses 24 s, accurate mode 18 s: beam 4 needs more compute per
window and benefits from shorter context. Both numbers came from "what still
fits in a `float[]` on a low-memory phone with room for the decoder".

## 4. Make resume the default, not an error path

Every job persists `segmentDone` and appends words to a log. A kill, a crash, a
dead battery — the next start says "redo at most one window" instead of "start
over". The extra cost is one `JSONObject` write per segment; the benefit is that
a 3-hour transcript cannot be lost to a phone call.

`decode()` writes `audio.part` and renames only on success. Without that, a
half-decoded file looks exactly like a decoded one and the queue produces
garbage.

## 5. The keyboard: three separate discoveries

**(a) It did not appear in the voice-input list.** The fix was not a permission
or an intent filter — it was the subtype: `imeSubtypeMode="voice"` in
`res/xml/method.xml`, plus `supportsSwitchingToNextInputMethod="true"`. That is
what Gboard's "voice input" chooser filters on.

**(b) `switchToPreviousInputMethod()` sometimes does nothing.** The framework
only remembers a previous IME if one was actually used. So leaving the sheet has
a chain: previous IME → next IME → system picker → `requestHideSelf`. Each step
re-checks whether we are still the current IME before trying the next, so a
successful switch never triggers the fallbacks.

**(c) Google's sheet does not close when you stop.** The first implementation
committed the text and switched back to the previous keyboard, which is what a
"voice key" feels like — and it is wrong. Google leaves the sheet open with the
mic ready for the next sentence; the arrow is the only way out. The app now
behaves the same, and hands-free mode removes even the tap.

## 6. Safety is a field property, not a user preference

A keyboard sees every field on the phone. Opening the microphone in a password
box would put a PIN into the recognition pipeline and into the last-result state.
`blockedField(EditorInfo)` therefore refuses: password variations, `TYPE_NULL`
editors, and anything marked `IME_FLAG_NO_PERSONALIZED_LEARNING`. This is
checked before the mic is started, not after text appears.

## 7. Raw ASR text is not sendable text

Recognizer output has no punctuation and no capitalization. Two cheap passes fix
most of it: spoken commands (`comma`, `new line`, `ویرگول`, `خط جدید`) and
sentence capitalization, then the user's own vocabulary (`heard=wanted`) for the
names a model always gets wrong. All of it is string work, so it costs nothing
and applies to dictation and the plain-text export (caption formats stay word-for-word so their timings keep matching the audio).

## 8. Downloads must be verifiable, or they are a liability

A model pack is a large binary that the app then executes inside the recogniser.
Downloading it over HTTPS is not enough: the file has to match what the catalog
described. Size first (cheap), SHA-256 when pinned, container magic last. The
`.part` + rename pattern means an interrupted download can never be adopted.

Two flavors exist so that the privacy claim stays literally true: `foss` has no
`INTERNET` permission in its manifest, so on that build the operating system,
not a promise, prevents network access.

## 9. Things that were deliberately not built

- **A QWERTY keyboard.** This is a voice sheet, like Google's; the system
  keyboard remains the typing keyboard.
- **Auto-return after each insert** (see 5c).
- **A bundled model.** It would triple the APK and decide the language for the
  user.
- **Cloud anything.** It is the one feature this app cannot have.
