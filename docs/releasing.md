# Releasing

Releases are signed APKs on GitHub Releases, updated on the device with
[Obtainium](https://github.com/ImranR98/Obtainium)
([ADR 0020](adr/0020-distribute-signed-apk-on-github-releases.md)).

Versions before 1.0.0 are development versions. A patch release (`0.1.z`)
keeps saved cards. A minor release (`0.y.0`) may change the database, and then
updating to it erases saved cards and analyses; the release notes say so. The
photos in the folder stay, so cards can be analyzed again, and cards synced to
contacts stay in contacts.

How to check a published APK is in the [README](../README.md#verify-a-download).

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
