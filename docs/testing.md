# Testing

How to run the unit tests, the Maestro flows on the emulator, and checks on a
physical device. First-time setup is in [development.md](development.md).

## Unit tests

```bash
android-dev gradle testDebugUnitTest lintDebug
android-dev gradle -Pyosuga.siwc=false testDebugUnitTest lintDebug
```

CI runs both builds, including the Compose screen tests.

Where a test goes:

- **Compose screen tests** go in `app/src/test/` (or `testSiwcEnabled/` /
  `testSiwcDisabled/` for flag-specific screens) and run on Robolectric. Annotate
  the class with `@RunWith(RobolectricTestRunner::class)`,
  `@GraphicsMode(GraphicsMode.Mode.NATIVE)` and
  `@Config(qualifiers = "w411dp-h914dp-xxhdpi")`; Robolectric's default screen
  (320x470dp) leaves parts of the screens off-screen, so `assertIsDisplayed`
  fails.
- **Instrumented tests** in `app/src/androidTest/` are only for what Robolectric
  cannot emulate, such as Android Keystore (`KeystoreSecretCipherTest`) and the
  Contacts Provider (`AndroidContactsAccessTest`, ADR 0018). CI does
  not run them; run them on the development AVD with
  `android-dev gradle connectedDebugAndroidTest`.
- **End-to-end flows** are Maestro flows, run on the emulator or a device as
  described below.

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

## Emulator and Maestro flows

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
   android-dev test -e APP_ID=com.yutakobayashi.yosuga -e READY_TEXT=yosuga \
     .maestro/smoke.yaml
   ```

   The folder grid flow (AC1) needs fixture images and a debug build. The
   setup script pushes fictional card images and enlarges the display so
   three thumbnails fit in a row:

   ```bash
   .maestro/setup-folder-grid.sh emulator-5554
   android-dev test -e APP_ID=com.yutakobayashi.yosuga .maestro/folder-grid.yaml
   ```

   The export flow uses the same setup. It saves one card through the debug
   seed link, exports it as vCard and CSV, and checks that the share sheet
   opens with `yosuga.vcf` / `yosuga.csv`:

   ```bash
   android-dev test -e APP_ID=com.yutakobayashi.yosuga .maestro/export-share.yaml
   ```

   The image detail flows use the same setup. The first one saves cards,
   opens the image detail, shares the copied image, then shares and deletes
   the only card of `card-b.jpg` (AC26: the copy and its shared copy are
   deleted, the original stays in the folder). Afterwards
   `adb -s emulator-5554 shell run-as com.yutakobayashi.yosuga ls cache/exports/images`
   lists only the shared copy of `card-c.jpg`. Then remove an original from the folder and check that the saved
   copy still opens from 「保存済み」 (AC21):

   ```bash
   android-dev test -e APP_ID=com.yutakobayashi.yosuga .maestro/image-detail.yaml
   adb -s emulator-5554 shell rm /sdcard/Pictures/yosuga-e2e/card-c.jpg
   android-dev test -e APP_ID=com.yutakobayashi.yosuga \
     .maestro/image-detail-original-removed.yaml
   ```

   The delete flow (ADR 0016) uses the same setup. It deletes an unprocessed
   image from the review screen and a saved image from the image detail with
   「写真ごと削除」, and checks that both leave the grid and the saved list.
   Afterwards only `card-c.jpg` remains in the folder:

   ```bash
   .maestro/setup-folder-grid.sh emulator-5554
   android-dev test -e APP_ID=com.yutakobayashi.yosuga .maestro/delete-image.yaml
   adb -s emulator-5554 shell ls /sdcard/Pictures/yosuga-e2e
   ```

   The alternate name flow (ADR 0008) uses the same setup. It checks that a
   candidate without an alternate-script name has no 「別表記」 row, then
   analyzes `card-a.jpg` with a fake card whose name is printed in kanji and
   Latin letters, and checks 「別表記」 on the review screen and the image
   detail:

   ```bash
   android-dev test -e APP_ID=com.yutakobayashi.yosuga .maestro/alternate-name.yaml
   ```

   The failure guidance flow (AC25, #62) uses the same setup. The debug link
   makes analysis fail as usage limit, temporarily unavailable, account not
   eligible, restricted, and re-sign-in required. The flow checks that usage
   limit shows 「使用量を管理」 as the primary action, that temporarily
   unavailable shows no 「設定を開く」 button, and that the other failures show
   their guidance and an 「設定を開く」 button:

   ```bash
   android-dev test -e APP_ID=com.yutakobayashi.yosuga .maestro/siwc-failure-guidance.yaml
   ```

   The capture flow (ADR 0014) uses the same setup and needs an AVD with
   Google Play services (the default `google_apis` image). It checks that
   「撮影」 is shown, that tapping it without a folder asks for one first and
   then opens the document scanner, and that the second tap opens the scanner
   without asking again. Without a Google account the AVD cannot download the
   scanner module and shows an error screen; the flow cancels it. The scanner
   screen itself is checked on a physical device:

   ```bash
   android-dev test -e APP_ID=com.yutakobayashi.yosuga .maestro/capture.yaml
   ```

   The QR flow (ADR 0013) has its own setup, which pushes one fictional card
   with a vCard QR code. The fake reading misreads the email and drops the
   mobile number and URL; the flow checks that the QR values replace them and
   carry the 「QR」 mark. The development AVD has no Play Store and cannot
   download the ML Kit barcode model, so the flow also replaces the QR scanner
   with one that returns the card's vCard (`qr=card-qr`). Without the model,
   analysis continues without QR values:

   ```bash
   .maestro/setup-qr.sh emulator-5554
   android-dev test -e APP_ID=com.yutakobayashi.yosuga .maestro/qr-overlay.yaml
   ```

   The two-sided flow (ADR 0014) pushes a fictional card as `front.jpg` and
   `back.jpg`. The development AVD cannot run the document scanner, so the
   flow records the pair with the debug seed link (`seed?name=…&back=…`)
   instead of capturing it. It checks that the folder grid marks the front
   「両面」 and hides the back, and that the image detail shows both sides:

   ```bash
   .maestro/setup-two-sided.sh emulator-5554
   android-dev test -e APP_ID=com.yutakobayashi.yosuga .maestro/two-sided.yaml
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
     -e APP_ID=com.yutakobayashi.yosuga \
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

## Contacts sync with DAVx⁵ on the emulator

Contacts sync (ADR 0018) depends on how DAVx⁵ treats contacts that another app
writes into its address-book account. That is DAVx⁵'s internal behaviour, not a
documented contract, so check it again after raising the DAVx⁵ version.
[Experiment 0002](experiments/0002-contacts-sync-via-davx5.md) records the
expected results (E2–E5).

1. Start the AVD and a CardDAV server on the host. The AVD reaches the host at
   `10.0.2.2`:

   ```bash
   nix run nixpkgs#radicale -- --hosts 0.0.0.0:5232 \
     --storage-filesystem-folder /tmp/radicale --auth-type none
   curl -u tester:x -X MKCOL -H 'Content-Type: application/xml' --data \
     '<mkcol xmlns="DAV:" xmlns:C="urn:ietf:params:xml:ns:carddav"><set><prop><resourcetype><collection/><C:addressbook/></resourcetype><displayname>Experiment</displayname></prop></set></mkcol>' \
     http://127.0.0.1:5232/tester/contacts/
   ```

2. Install DAVx⁵ from F-Droid (`at.bitfire.davdroid`), open its login screen
   with the server prefilled, and finish the account in the UI. Then grant the
   contacts permissions and turn on sync for the address book in the CardDAV
   tab:

   ```bash
   adb -s emulator-5554 install davx5.apk
   adb -s emulator-5554 shell am start -n at.bitfire.davdroid/.ui.setup.LoginActivity \
     -d http://10.0.2.2:5232/tester/ --es username tester --es password x
   adb -s emulator-5554 shell pm grant at.bitfire.davdroid android.permission.READ_CONTACTS
   adb -s emulator-5554 shell pm grant at.bitfire.davdroid android.permission.WRITE_CONTACTS
   ```

3. In yosuga, save a few cards (for example with `.maestro/image-detail.yaml`),
   open settings, choose the address book under 「連絡先との同期」, and wait
   about a minute. Each saved card appears on the server as `<card UID>.vcf`
   with the same `UID`:

   ```bash
   ls /tmp/radicale/collection-root/tester/contacts/
   adb -s emulator-5554 shell content query \
     --uri content://com.android.contacts/raw_contacts \
     --projection _id:dirty:deleted:sourceid:sync1
   ```

4. Edit one vCard on the server (add a `NOTE` line), delete
   `.Radicale.cache` in the collection, sync in DAVx⁵, and press 「今すぐ同期」
   in yosuga. The card is reported as edited in contacts and is not overwritten.

`AndroidContactsAccessTest` checks the Contacts Provider round trip on its own,
without DAVx⁵:

```bash
android-dev gradle :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.yutakobayashi.yosuga.data.contacts.AndroidContactsAccessTest
```

## Physical device

Select the device explicitly with `adb -s SERIAL`, and pass
`ANDROID_DEV_DEVICE=SERIAL` to `android-dev test`.

### Sign in with ChatGPT on a device

A debug build with SIWC also adds `SiwcDebugActivity`, a bare screen for
checking sign-in, token refresh and sign-out on a device. It shows the state
and the access token expiry, never token or `client_id` values. Sign in with a
test ChatGPT account:

```bash
adb -s SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
adb -s SERIAL shell am start -n \
  com.yutakobayashi.yosuga/com.yutakobayashi.yosuga.siwc.debug.SiwcDebugActivity
```

Approving the ChatGPT consent screen needs a person; everything else (install,
launch, taps, screenshots, `logcat`) can be driven over adb. Do not copy token,
authorization code or `client_id` values into logs, screenshots or issues.

### adb over Tailscale

`adb tcpip` keeps working over mobile data when the phone and the host are on
the same tailnet, unlike Android's Wireless debugging, which needs Wi-Fi.
Connect the phone over USB once, then:

```bash
adb -s SERIAL tcpip 5555
adb connect PHONE_TAILSCALE_IP:5555
adb -s PHONE_TAILSCALE_IP:5555 shell getprop ro.product.model
```

The TCP mode lasts until the phone reboots. Port 5555 is open on every network
the phone joins, and any computer already authorized for adb gets full access,
so avoid public Wi-Fi while it is on.

## README screenshots

The screenshots in the README come from a Maestro flow that runs the debug
build with fictional cards and a fake analysis client, so no request is sent
and no real card appears. To retake them, with the emulator running as above:

```bash
.maestro/setup-demo.sh emulator-5554
android-dev test -e APP_ID=com.yutakobayashi.yosuga .maestro/demo.yaml
scripts/readme-screenshots "$(ls -d .android-dev/maestro-home/.maestro/tests/*/demo/takeScreenshot | tail -1)"
```

`setup-demo.sh` pushes the card images in `.maestro/fixtures/demo/` and turns
on the system UI demo mode, which fixes the clock and status icons. Turn it off
with `adb -s emulator-5554 shell am broadcast -a com.android.systemui.demo -e command exit`.
The flow saves `home.png`, `review.png` and `detail.png`; the script joins
them into `docs/images/screenshots.png`.
