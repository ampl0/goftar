# Publishing this repository

Everything below is a one-time setup after you create the GitHub repo.

## 1. Put your name where `OWNER` is

There are exactly two places:

```bash
# in the app (default catalog location)
sed -i 's|OWNER/goftar|YOURNAME/goftar|' app/src/main/java/dev/goftar/app/ModelCatalog.java
# in the catalog itself (download URLs)
sed -i 's|OWNER/goftar|YOURNAME/goftar|g' model-catalog.json
```

If you also want a different package id (it is permanent for installed users —
changing it later loses their keyboard selection and stored transcripts):

```bash
grep -rl 'dev\.goftar\.app' app/src app/build.gradle | xargs sed -i 's|dev\.goftar\.app|dev\.YOURNAME\.goftar|g'
mkdir -p app/src/main/java/dev/YOURNAME && mv app/src/main/java/dev/goftar/app app/src/main/java/dev/YOURNAME/app
rmdir app/src/main/java/dev/goftar
# then fix the class reference in res/layout/ime_keyboard.xml (dev.goftar.app.WaveView)
```

## 2. Push

```bash
git init -b main          # if not already a repo
git add .
git commit -m "Goftar 4.0: offline transcription, captions and a voice keyboard"
git remote add origin https://github.com/YOURNAME/goftar.git
git push -u origin main
```

Use a fine-grained token with `contents: write` for this repository, stored as a
secret in your environment — never committed. If you use the Freebuff workspace,
put it under *Settings → Project settings → Secrets* as `GH_TOKEN` and the agent
can push; a token pasted into a chat should be rotated.

## 3. Release signing

```bash
keytool -genkeypair -v -keystore release.keystore -alias goftar \
        -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 release.keystore > keystore.b64   # keep both out of git
```

Repository secrets for `.github/workflows/release.yml`:

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | contents of `keystore.b64` |
| `KEYSTORE_PASSWORD` | keystore password |
| `KEY_ALIAS` | `goftar` |
| `KEY_PASSWORD` | key password |

Local release build:

```bash
export GOFTAR_KEYSTORE=$PWD/release.keystore
export GOFTAR_KEYSTORE_PASSWORD=…
export GOFTAR_KEY_ALIAS=goftar
export GOFTAR_KEY_PASSWORD=…
./gradlew assembleFullRelease assembleFossRelease
```

Then tag and let CI attach the APKs:

```bash
git tag v4.0 && git push origin v4.0
```

## 4. Model assets

Follow [MODELS.md](MODELS.md): create a `models-v1` release with `fa.tzf` and
`silero_vad.onnx`, pin their sizes and SHA-256 in `model-catalog.json`, and make
sure the catalog URL in the app resolves (raw `main` is fine).

## 5. Repository settings that make it findable

Topics (GitHub → About → gear):

```
android  speech-to-text  offline  asr  voice-typing  input-method  ime  farsi  persian
subtitle  srt  captions  whisper  tinyasr  on-device  privacy  java  arm64
```

Description:

> Offline speech to text, SRT/VTT captions and a Google-style voice keyboard for
> Android — Persian and English, no cloud, no account.

Also worth setting:

- **Releases**: mark `v4.0` as *latest*; attach `SHA256SUMS.txt` (the workflow does).
- **Social preview**: upload `docs/assets/logo.svg` rendered to 1280×640.
- **Issues**: a template asking for Diagnostics output and the build flavor.

## 6. F-Droid / IzzyOnDroid

The `foss` flavor is the one to submit: GPL-3.0, no `INTERNET`, no
anti-features beyond `NonFreeNet`-free… actually none, since it cannot use the
network at all. Add fastlane metadata under `fastlane/metadata/android/en-US/`
(`title.txt`, `short_description.txt`, `full_description.txt`, `changelogs/14.txt`,
`images/phoneScreenshots/`) and point the build recipe at
`assembleFossRelease`.

## 7. What not to commit

`local.properties`, `release.keystore`, `*.jks`, `.env`, `build/`, `.gradle/`, and
the `ref-*` upstream checkouts. All of these are already in `.gitignore`.
