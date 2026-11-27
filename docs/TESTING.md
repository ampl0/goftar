# Device test checklist

Goftar's interesting behaviour lives in the microphone, the native engine and the
IME — none of which a build server can exercise. This is the list to run on a
real arm64 phone, in order.

## What is verified without a device

- Both flavors compile (`assembleFullDebug`, `assembleFossDebug`).
- `full` declares `INTERNET` + `ACCESS_NETWORK_STATE`; `foss` declares neither.
- Label is `Goftar`, `versionCode 14`, `versionName 4.0` / `4.0-foss`.
- Every layout id referenced from Java exists in the compiled resources; the new
  strings are present in `en` and `fa`.

## What is **not** verified yet

- Anything that needs a microphone or the native library: recognition, RTF,
  waveform, IME insertion.
- Rendering: the sheet, the setup card, the caption list, RTL layout in Persian.
- Model download against a real release asset.
- Android 14/15 foreground-service time limits on very long jobs.

## Checklist

### Setup
1. Fresh install → the app opens without a pack; the setup card shows four `○`.
2. Download the Persian pack and the VAD → steps tick; the spinner fills.
3. `foss` build: the downloads card says to import manually; import the two files
   by hand → the same steps tick.

### Queue
4. Transcribe a 2-minute clip → progress moves, words appear, `x RTF` is shown at
   the end. Note the number; it is the only speed claim worth repeating.
5. Transcribe a 1-hour video with the screen off, then airplane mode on. It must
   finish; no network is used.
6. Kill the app from the recents screen mid-job → reopen → the job resumes and
   the transcript has no missing middle.
7. Cancel a job → it stops, and finished segments stay.
8. Export SRT + word-level SRT + VTT + JSON for the same job → cue times match.

### Captions
9. Open the job, tap a caption line → audio plays from that timestamp; Play/Pause works.
10. Rotate the phone while playing → no crash (player is released on destroy).

### Keyboard
11. Enable the keyboard, select it in a text field → the sheet opens and starts
    listening (if a model is installed).
12. Dictate "سلام، حالت چطوره؟" → Persian text appears with punctuation.
13. Say "hello comma world period" in an English field → "Hello, world."
14. Stop, then wait: the sheet must stay open with "tap the mic to speak again".
15. Tap the back arrow → the previous keyboard returns. Also test hardware back.
16. Gear → the app opens on its main screen.
17. Undo → exactly the inserted text is removed. Delete-word → one word.
18. Hands-free toggle on → speak two sentences with a pause; both are inserted
    without touching the screen.
19. Focus a password field → the sheet says voice input is off and never listens.
20. Add `tehran=تهران` to the vocabulary, dictate "tehran" → the replacement appears.

### Persian UI
21. Set the phone language to Persian → every screen is RTL, no clipped text, no
    untranslated English except export format names.

### Diagnostics
22. Diagnostics shows the ABI, engine version, pack checksums, IME state.

## Reporting a failure

Include: `Diagnostics` output (Copy), the log from *Copy log*, the phone model and
Android version, and whether the `full` or `foss` build was installed.
