# Development

How to build yosuga and find your way around the repository. How the code is
organized is in [architecture.md](architecture.md), how to run tests in
[testing.md](testing.md), and how to cut a release in
[releasing.md](releasing.md).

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
([ADR 0006](adr/0006-siwc-feature-flag-via-gradle-property.md)). It is on
by default ([ADR 0009](adr/0009-enable-siwc-by-default.md)). A build with
`-Pyosuga.siwc=false` contains no SIWC code, screens or strings, for example to
ship BYO only if the SIWC terms change. CI builds both ways:

```bash
android-dev gradle -Pyosuga.siwc=false assembleDebug testDebugUnitTest lintDebug
```

With the flag on, the settings screen lets the user choose the auth method,
and analysis uses only the chosen one. The SIWC settings UI and its strings
live in `app/src/siwcEnabled/`.

## Testing

Unit tests, Maestro flows on the emulator, and device checks (including SIWC
sign-in and adb over Tailscale) are in [testing.md](testing.md).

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
docs/development.md   this page
docs/releasing.md     how releases are built, signed and published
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
