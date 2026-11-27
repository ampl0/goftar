# Contributing

Thanks for looking. A few things make changes easy to review here.

## Before you start

- Read [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the threading rule and the
  queue guarantees — most bugs in this app are violations of one of those.
- Read [docs/AGENTS.md](docs/AGENTS.md) for the build commands and the style of
  the code (plain Views, no new dependencies without a reason).

## Kinds of help that are most useful

1. **Device reports** — the checklist in [docs/TESTING.md](docs/TESTING.md), on a
   phone model we have not seen. Especially: RTF numbers, Android 13+ notification
   behaviour, and whether the keyboard appears in your OEM's voice-input list.
2. **Translations** — `app/src/main/res/values-<lang>/strings.xml`. Persian is
   complete; anything else is welcome.
3. **Model packs** — other languages converted to `.tzf`, with a size and SHA-256
   in `model-catalog.json`.

## Pull requests

- One concern per PR, with the *why* in the description.
- Build both flavors before pushing:
  `./gradlew assembleFullDebug assembleFossDebug`.
- If you touch the IME or the queue, say in the PR what you ran from
  `docs/TESTING.md` — and say plainly what you could not test.
- Never weaken the `foss` flavor's lack of `INTERNET`, and never add a code path
  that uploads audio or text.

## Licence

By contributing you agree that your changes are licensed under
GPL-3.0-or-later, the licence of this project.
