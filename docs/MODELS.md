# Model packs

Goftar ships **no** model. It needs two files in `filesDir/tinyasr`:

| File | What it is | Needed |
|---|---|---|
| `*.tzf` | A quantised tinyasr pack (magic `TZF`), one or more languages | yes |
| `silero_vad.onnx` | Silero voice activity detector, used to cut at silences | yes for the queue |
| `tinylid.bin` | Optional language identification model | no |

Nothing else in the app knows where they came from. They can be downloaded
(`full` build), imported by hand (`full` and `foss`), or already be there:
`bundled` carries `fa.tzf` and `silero_vad.onnx` in `assets/models` and copies
them into `filesDir/tinyasr` on first launch.

## Getting them onto the phone

**Bundled**: the `bundled` flavor ships the Persian pack and the VAD inside the
APK, stored uncompressed (`androidResources { noCompress += ["tzf", "onnx"] }`).
`ModelStore.startBundled` runs from `Application.onCreate`, copies each file as
`<name>.part` and renames it into place; the transcription service, the
recognition service and the keyboard all call `ModelStore.awaitBundled` before
they load the engine, so a job queued in the first second after install waits
instead of failing. Nothing is copied again once the file is there.

**In the app**: *Download model packs* → pick the pack → wait. Each download is
written as `<name>.part`, size-checked, SHA-256-checked when the catalog pins a
hash, container-checked (`ModelStore.adopt`), then renamed into place.

**By hand**: *Import models* → select the `.tzf` (optionally `.gz`) and
`silero_vad.onnx`. Import accepts gzipped packs, since that is how they are
usually distributed.

## The catalog

`model-catalog.json` at the repository root is what the app fetches. It is also
attached to each release, so the `latest` URL always describes the current packs.

```json
{
  "version": 1,
  "packs": [
    {
      "name": "Persian (fa)",
      "file": "fa.tzf",
      "langs": "fa",
      "size": 34619123,
      "sha256": "…64 hex chars, or empty to skip the check…",
      "url": "https://github.com/OWNER/goftar/releases/download/models-v1/fa.tzf"
    }
  ],
  "components": [
    {
      "name": "Silero VAD",
      "file": "silero_vad.onnx",
      "size": 2327524,
      "sha256": "",
      "url": "https://github.com/OWNER/goftar/releases/download/models-v1/silero_vad.onnx"
    }
  ]
}
```

- `file` must end in `.tzf`, or be exactly `silero_vad.onnx` / `tinylid.bin`;
  anything else is rejected before a byte is downloaded.
- `size` is enforced. `sha256` is enforced when non-empty. Pin hashes for
  anything you publish — it is the only defence against a swapped asset.
- A user can point the app at a different catalog URL in *Download model packs →
  Catalog URL*, which is enough to run a mirror.

## Publishing a release with packs

```bash
# 1. compute what you are about to publish
sha256sum fa.tzf silero_vad.onnx

# 2. put the hashes and sizes into model-catalog.json, commit it

# 3. create the release and attach the files
gh release create models-v1 fa.tzf silero_vad.onnx \
   --title "Model packs v1" --notes "Persian pack + Silero VAD"

# 4. the catalog is served from main, or attach it to the release too:
gh release upload models-v1 model-catalog.json --clobber
```

Keep pack releases separate from app releases: the app tag (`v4.0`) carries
APKs, the pack tag (`models-v1`) carries `.tzf` files. That way a model update
does not force an app update.

## Where the files come from

tinyasr packs are conversions of OpenAI Whisper checkpoints to the engine's
quantised format. Two practical routes:

1. The upstream project's conversion scripts (`ref-tinyasr` in a development
   checkout), run on a desktop.
2. An existing `*.tzf` exported from Telegram's on-device transcription feature,
   which uses the same container.

Either way the file is verified by magic bytes on import, so a wrong file fails
loudly instead of crashing the engine.

The catalog's **Shenava Rizeh v1.5** pack is a Persian + English fine-tune by
[Reza2kn](https://huggingface.co/Reza2kn) published in this repository's
[`models-v1`](https://github.com/ampl0/goftar/releases/tag/models-v1) release;
see the credits in [README.md](../README.md#credits-and-licence).

## Storage cost

| Pack | Size |
|---|---|
| Shenava Rizeh v1.5 `shenava-rizeh-v1.5.tzf` | ~33 MB |
| Persian `fa.tzf` | ~33 MB |
| `silero_vad.onnx` | ~2.2 MB |

A 3-hour video adds a temporary 16 kHz mono PCM file (~330 MB) that is deleted as
soon as its transcript is written. If the phone is tight on space, transcribe
shorter files or keep the queue small — the PCM for the *active* job is the only
large temporary file.
