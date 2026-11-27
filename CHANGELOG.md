# Changelog

## 4.0 — first public shape

- **Rebrand**: the app is now *Goftar* (`dev.goftar.app`), with a new adaptive
  icon, themed-icon layer, brand palette and bilingual name (گفتار).
- **Model catalog + download**: packs are listed from `model-catalog.json` and
  downloaded from GitHub Releases with size and SHA-256 verification, next to
  the existing manual import.
- **Two builds**: `full` (network for downloads) and `foss` (no `INTERNET`
  permission at all).
- **Voice keyboard**:
  - never listens in password / `NO_PERSONALIZED_LEARNING` / `TYPE_NULL` fields;
  - undo the last insertion, delete the last word;
  - hands-free continuous dictation;
  - bilingual decoding (pinned language + system language);
  - spoken punctuation and commands, plus the vocabulary list;
  - camera-style polish: gear opens the app, back arrow and hardware back leave the sheet.
- **Caption review** in the job screen: tap a line to play the audio from there.
- **Setup checklist** driven by real system state, plus an in-app test field.
- **Diagnostics** dialog: ABI, engine version, pack checksums, IME state, last
  native crash marker.
- **Vocabulary** settings: `heard=wanted` replacements applied to dictation and transcripts.
- Persian UI completed for every new string.

## 3.3

- Voice subtype metadata so the keyboard appears in system voice-input lists.
- Dictation language follows the phone's locale.
- Persian translation.

## 3.0

- Streaming decode (fixes the out-of-memory failure on long files).
- Foreground queue with per-segment recovery.
- SRT / word-level SRT / VTT / JSON exports.
- Voice IME with live composing text.
