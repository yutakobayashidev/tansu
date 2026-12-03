# tansu

A minimal Android app that turns business-card photos in a folder into vCard/CSV, using ChatGPT plan sign-in or an OpenAI-compatible API.

This repository currently contains the project scaffold only. The app feature is
not implemented yet; the agreed domain terms and decisions live in
[GLOSSARY.md](GLOSSARY.md) and [docs/adr](docs/adr).

## Requirements

- Linux x86_64 with Nix (flakes enabled)
- Optional: `/dev/kvm` for the emulator

The Android SDK, JDK 21, Gradle-facing tools, ADB, and Maestro come from the
Nix dev shell. Do not install SDK components with `sdkmanager`; change
`flake.nix` and re-enter the shell instead.

## Getting started

```bash
nix develop
android-dev doctor
```

Point Gradle at the SDK from the dev shell. `local.properties` is ignored by
Git, so create it locally with the value of `$ANDROID_HOME`:

```bash
printf 'sdk.dir=%s\n' "$ANDROID_HOME" > local.properties
```

Build and check:

```bash
android-dev gradle assembleDebug testDebugUnitTest lintDebug
```

Sign in with ChatGPT (SIWC) lives in the `siwc/` module, and `app` depends on it
only when the Gradle property `tansu.siwc` is `true`. The default in
`gradle.properties` is `false`, so a plain build contains no SIWC code
([ADR 0006](docs/adr/0006-siwc-feature-flag-via-gradle-property.md)). To build
with SIWC, pass the property on the command line; CI builds both ways:

```bash
android-dev gradle -Ptansu.siwc=true assembleDebug testDebugUnitTest lintDebug
```

With SIWC, the settings screen lets the user choose the auth method (API key
or ChatGPT sign-in), and analysis uses only the chosen one. The SIWC part of
that screen and its strings live in `app/src/siwcEnabled/` next to the
registration code, so a build without the flag shows the BYO settings only.

A debug build with SIWC also adds `SiwcDebugActivity`, a bare screen for
checking sign-in, token refresh and sign-out on a device. It shows the state
and the access token expiry, never token or `client_id` values. Sign in with a
test ChatGPT account:

```bash
adb -s SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
adb -s SERIAL shell am start -n \
  dev.yutakobayashi.tansu/dev.yutakobayashi.tansu.siwc.debug.SiwcDebugActivity
```

JVM unit tests share helpers in `app/src/test/kotlin/.../testing/`:

- `AnalysisFixture`: six fixed analysis responses in
  `app/src/test/resources/fixtures/analysis/` (Japanese, English, three people,
  no card, missing `FN` / malformed `EMAIL`, commas, quotes and line breaks).
  All values are fictional.
- `FakeAnalysisClient`: returns queued results without HTTP and counts calls.
- `MockAnalysisServer`: a `MockWebServer` JUnit rule that serves fixtures as
  Chat Completions responses, HTTP errors, or SSE streams (`Sse`).
- `Golden`: byte-for-byte comparison against `app/src/test/golden/`. On a
  mismatch the actual output is written to `app/build/golden-actual/`.
  Review the diff, then accept it with:

  ```bash
  android-dev gradle testDebugUnitTest -PupdateGoldens
  ```

The pinned SDK is API 36 with Build Tools 36.0.0. The app uses
`compileSdk = 36`, `minSdk = 26`, and `jvmToolchain(21)`.

## Emulator

`emulator = false` is the default in `flake.nix`, so image downloads and AVD
setup are skipped for build-only work and CI. Enable it only when running
Maestro flows:

1. Set `emulator = true` in `perSystem.ashiba.android` in `flake.nix`.
2. Re-enter the shell and create/start the AVD:

   ```bash
   nix develop
   android-dev avd-create
   android-dev avd-start
   ```

3. Install the APK and run the flow from another shell:

   ```bash
   adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
   android-dev test -e APP_ID=dev.yutakobayashi.tansu -e READY_TEXT=tansu \
     .maestro/smoke.yaml
   ```

   The folder grid flow (AC1) needs fixture images and a debug build. The
   setup script pushes fictional card images and enlarges the display so
   three thumbnails fit in a row:

   ```bash
   .maestro/setup-folder-grid.sh emulator-5554
   android-dev test -e APP_ID=dev.yutakobayashi.tansu .maestro/folder-grid.yaml
   ```

   The export flow uses the same setup. It saves one card through the debug
   seed link, exports it as vCard and CSV, and checks that the share sheet
   opens with `tansu.vcf` / `tansu.csv`:

   ```bash
   android-dev test -e APP_ID=dev.yutakobayashi.tansu .maestro/export-share.yaml
   ```

   The image detail flows use the same setup. The first one saves cards,
   opens the image detail, shares the copied image, then shares and deletes
   the only card of `card-b.jpg` (AC26: the copy and its shared copy are
   deleted, the original stays in the folder). Afterwards
   `adb -s emulator-5554 shell run-as dev.yutakobayashi.tansu ls cache/exports/images`
   lists only the shared copy of `card-c.jpg`. Then remove an original from the folder and check that the saved
   copy still opens from 「保存済み」 (AC21):

   ```bash
   android-dev test -e APP_ID=dev.yutakobayashi.tansu .maestro/image-detail.yaml
   adb -s emulator-5554 shell rm /sdcard/Pictures/tansu-e2e/card-c.jpg
   android-dev test -e APP_ID=dev.yutakobayashi.tansu \
     .maestro/image-detail-original-removed.yaml
   ```

   The alternate name flow (ADR 0008) uses the same setup. It checks that a
   candidate without an alternate-script name has no 「別表記」 row, then
   analyzes `card-a.jpg` with a fake card whose name is printed in kanji and
   Latin letters, and checks 「別表記」 on the review screen and the image
   detail:

   ```bash
   android-dev test -e APP_ID=dev.yutakobayashi.tansu .maestro/alternate-name.yaml
   ```

   The failure guidance flow (AC25) uses the same setup. The debug link makes
   analysis fail as usage limit, plan unavailable, and re-sign-in required,
   and checks that each failure shows its guidance and an 「設定を開く」 button:

   ```bash
   android-dev test -e APP_ID=dev.yutakobayashi.tansu .maestro/siwc-failure-guidance.yaml
   ```

   The import flow (AC14, AC19) runs the whole path in one flow: API key
   settings, folder selection, analysis, save, and vCard sharing. It uses the
   same setup, analyzes `card-c.jpg`, and saves three screenshots to the
   `takeScreenshot/` directory under `--test-output-dir`. After opening the
   image, analysis and save take two taps.

   On a physical device, pass a real OpenAI-compatible endpoint. The flow
   saves the settings, checks the connection, and sends the image over HTTP.
   The folder picker steps expect DocumentsUI in English:

   ```bash
   .maestro/setup-folder-grid.sh SERIAL
   ANDROID_DEV_DEVICE=SERIAL android-dev test --test-output-dir captures/import-e2e \
     -e APP_ID=dev.yutakobayashi.tansu \
     -e BASE_URL=https://api.openai.com/v1 -e MODEL=MODEL_ID -e API_KEY="$OPENAI_API_KEY" \
     .maestro/import-e2e.yaml
   adb -s SERIAL shell wm size reset && adb -s SERIAL shell wm density reset
   ```

   Without an API key, add `-e FAKE_ANALYSIS=true` to replace the analysis
   client with the debug fake (three candidates). Omit `BASE_URL` to skip the
   settings steps as well. To exercise the settings screen without a key,
   point `BASE_URL` at an endpoint that answers `GET /models` with 2xx, such as
   `https://httpbin.org/anything` with a dummy key.

   On a device whose system locale is not English, switch only DocumentsUI to
   English for the run with a per-app locale, then clear it afterwards:

   ```bash
   adb -s SERIAL shell cmd locale set-app-locales com.google.android.documentsui \
     --user 0 --locales en-US
   adb -s SERIAL shell cmd locale set-app-locales com.google.android.documentsui --user 0
   ```

   A password manager's save dialog can cover the app while the settings
   screen stores the API key. If that happens, decline it and temporarily
   disable the autofill service while running the flow.

Return `emulator` to `false` before committing unless a change genuinely needs
an emulator in CI.

## Layout

```
app/                  Android application module
  src/main/           production sources and resources
  src/test/           JVM unit tests
  src/androidTest/    instrumented tests
  src/siwcEnabled/    wiring compiled only with -Ptansu.siwc=true
  src/siwcDisabled/   wiring compiled otherwise
analysis-core/        analysis client interface, shared prompt and schema (ADR 0007)
siwc/                 Sign in with ChatGPT module (ADR 0006)
docs/adr/             architecture decision records
.maestro/             Maestro UI flows
flake.nix             development shells and pinned Android SDK
GLOSSARY.md           domain terms used by the app and docs
```

## Agent skills

Entering the dev shell deploys the Android skills into `.agents/`, `.codex/`,
`.claude/`, and `.opencode/`. These directories are generated and ignored by
Git; keep repository-owned skills elsewhere.

## License

Apache-2.0. See [LICENSE](LICENSE).
