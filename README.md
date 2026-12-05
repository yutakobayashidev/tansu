# yosuga

A minimal Android app that turns business-card photos in a folder into vCard/CSV, using ChatGPT plan sign-in or an OpenAI-compatible API.

Pick a folder of card photos, analyze one image, review the candidates, and
save them as cards. Saved cards export as vCard 4.0 or CSV through the share
sheet. On devices with Google Play services, **撮影** on the home screen scans
a card (front, and optionally back) with the ML Kit document scanner and saves
it to the folder, which needs write access to the folder
([ADR 0014](docs/adr/0014-capture-with-document-scanner-and-two-sided-cards.md)).
When analysis is set up, each captured card is analyzed in the background while
the scanner reopens for the next card; review the results later from the folder
([ADR 0015](docs/adr/0015-continuous-capture-with-background-analysis.md)).
Saved cards can also be written to the phone's contacts, into an address book
that [DAVx⁵](https://www.davx5.com/) syncs to a CardDAV server; choose the
address book in settings
([ADR 0018](docs/adr/0018-sync-cards-to-contacts-for-carddav.md)).
Analysis uses one of two auth methods:

- **API key (BYO)**: any OpenAI-compatible API, via Chat Completions. Always
  available.
- **Sign in with ChatGPT (SIWC)**: the user's ChatGPT plan, via the Responses
  API. Behind a build-time flag that is on by default.

Domain terms are in [GLOSSARY.md](GLOSSARY.md) and decisions in
[docs/adr](docs/adr).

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
printf 'sdk.dir=%s\n' "$ANDROID_HOME" > local.properties
android-dev gradle assembleDebug testDebugUnitTest lintDebug
```

`local.properties` is ignored by Git.

The pinned SDK is API 36 with Build Tools 36.0.0. The app uses
`compileSdk = 36`, `minSdk = 26`, and `jvmToolchain(21)`.

## Sign in with ChatGPT

SIWC lives in the `siwc/` module, and `app` depends on it only when the Gradle
property `yosuga.siwc` is `true`
([ADR 0006](docs/adr/0006-siwc-feature-flag-via-gradle-property.md)). It is on
by default ([ADR 0009](docs/adr/0009-enable-siwc-by-default.md)). A build with
`-Pyosuga.siwc=false` contains no SIWC code, screens or strings, for example to
ship BYO only if the SIWC terms change. CI builds both ways:

```bash
android-dev gradle -Pyosuga.siwc=false assembleDebug testDebugUnitTest lintDebug
```

With the flag on, the settings screen lets the user choose the auth method,
and analysis uses only the chosen one. The SIWC settings UI and its strings
live in `app/src/siwcEnabled/`.

## Releasing

Releases are signed APKs on GitHub Releases, updated on the device with
[Obtainium](https://github.com/ImranR98/Obtainium)
([ADR 0020](docs/adr/0020-distribute-signed-apk-on-github-releases.md)).

Versions before 1.0.0 are development versions. A patch release (`0.1.z`)
keeps saved cards. A minor release (`0.y.0`) may change the database, and then
updating to it erases saved cards and analyses; the release notes say so. The
photos in the folder stay, so cards can be analyzed again, and cards synced to
contacts stay in contacts.

To check that an APK is ours:

- Package name: `com.yutakobayashi.yosuga`
- SHA-256 of the signing certificate:
  `1C:9A:48:C6:8B:46:28:E4:97:EA:7E:18:22:0C:2F:90:11:27:4C:FC:C1:BB:B5:58:BF:4E:58:64:75:35:24:C5`
- Provenance: `gh attestation verify yosuga-<version>.apk --repo yutakobayashidev/yosuga`

To cut a release:

1. Raise `yosuga.version` in `gradle.properties` and merge the pull request.
2. Tag that commit on `main` with `v` + the version and push the tag:
   `git tag v0.1.0 && git push origin v0.1.0`.
3. Approve the `sign` job of the Release workflow run.

The workflow builds without the key, signs with `scripts/sign-apk` in the
`release` environment, attests the APK and publishes `yosuga-<version>.apk`.
A tag cannot be moved or deleted, so a failed release needs a new version.

The `release` environment holds the key:

| Name | Kind | Value |
| --- | --- | --- |
| `RELEASE_KEYSTORE_BASE64` | secret | The PKCS #12 keystore, base64-encoded |
| `RELEASE_KEYSTORE_PASSWORD` | secret | The keystore password |
| `RELEASE_KEY_ALIAS` | variable | The key's alias |
| `RELEASE_CERT_SHA256` | variable | SHA-256 of the signing certificate; the workflow fails if the APK is signed by another |

Create the key once with `scripts/setup-release-key`. It needs the 1Password
CLI (`op`) and `gh`, both signed in. It generates an RSA 4096 key valid for
10,000 days, stores the keystore and its password in 1Password, reads them
back to check, and only then registers the four values above. It prints the
certificate's SHA-256 and never the key or the password, and it refuses to run
when a key is already registered. Losing the 1Password item means no further
updates to installed copies.

The certificate's name is public and cannot change; set `DNAME` to override the
default (`CN=Yuta Kobayashi, C=JP`).

To sign a local build with the same checks:

```bash
android-dev gradle assembleRelease
KEYSTORE=... KEYSTORE_PASSWORD=... KEY_ALIAS=yosuga CERT_SHA256=... \
  scripts/sign-apk app/build/outputs/apk/release/app-release-unsigned.apk yosuga.apk
```

## Testing

Unit tests, Maestro flows on the emulator, and device checks (including SIWC
sign-in and adb over Tailscale) are in [docs/testing.md](docs/testing.md).

## Layout

```
app/                  Android application module
  src/main/           production sources and resources
  src/test/           JVM unit tests
  src/androidTest/    instrumented tests
  src/siwcEnabled/    SIWC wiring and settings UI, only with -Pyosuga.siwc=true
  src/siwcDisabled/   wiring compiled otherwise
analysis-core/        analysis client interface, shared prompt and schema (ADR 0007)
siwc/                 Sign in with ChatGPT module (ADR 0006)
docs/architecture.md  modules, data flow and stored data, with diagrams
docs/adr/             architecture decision records
docs/experiments/     SIWC reachability experiments
docs/testing.md       how to run tests and device checks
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
