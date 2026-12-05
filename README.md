<h1 align="center">yosuga</h1>

<p align="center">
  Turn business-card photos into contacts, on your phone, with the AI you already pay for.
</p>

<p align="center">
  <a href="https://github.com/yutakobayashidev/yosuga/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/yutakobayashidev/yosuga"></a>
  <a href="https://github.com/yutakobayashidev/yosuga/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/yutakobayashidev/yosuga/actions/workflows/ci.yml/badge.svg"></a>
  <a href="LICENSE"><img alt="License: Apache-2.0" src="https://img.shields.io/github/license/yutakobayashidev/yosuga"></a>
  <img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white">
</p>

<p align="center">
  <img alt="The folder of card photos, the review screen with the fields read from a card, and a saved card" src="docs/images/screenshots.png" width="820">
</p>

yosuga is a small Android app for people who collect business cards and want
them in their contacts. Scan a card or point the app at a folder of photos; it
reads each card with a language model, shows you what it read, and saves what
you confirm. The cards in the screenshots are fictional.

The name is the Japanese word *yosuga* (縁): something to hold on to, a way
back to a person.

## Features

- **Scan cards.** Capture a card, front and back, with the built-in document
  scanner; the two sides are read together as one card. Photos you already
  have can be imported from a folder too, one side per photo.
- **Review before saving.** Nothing is saved until you confirm it. See what
  was read next to the photo, drop a wrong candidate, or keep several people
  from one photo.
- **Fix what was misread.** Edit any field of a saved card, or analyze a photo
  again at any time. Values you corrected by hand are kept when a photo is
  analyzed again, unless you choose the new reading.
- **Bring your own AI.** Use any OpenAI-compatible API with your own key, or
  sign in with ChatGPT and use your existing plan. One request per card, with
  no automatic retries.
- **Made for Japanese cards.** Names printed in both kanji and Latin letters,
  departments and titles, mobile and fax numbers, and QR codes read on the
  device.
- **Finds the same person twice.** When a new card looks like someone you
  already saved, even with an old character form in the name (髙 for 高),
  yosuga asks whether to merge and keeps both photos.
- **Your contacts, your server.** Write cards into an address book that
  [DAVx⁵](https://www.davx5.com/) syncs to your CardDAV server, or export
  vCard 4.0 and CSV.
- **No yosuga server.** Photos and cards stay on the phone. The card image goes
  to the model provider you chose, and nothing else leaves unless you export
  or sync it.

## Install

yosuga is distributed as a signed APK on GitHub Releases. It is not on Google
Play or F-Droid.

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22com.yutakobayashi.yosuga%22%2C%22url%22%3A%22https%3A//github.com/yutakobayashidev/yosuga%22%2C%22author%22%3A%22yutakobayashidev%22%2C%22name%22%3A%22yosuga%22%7D"><img alt="Get it on Obtainium" src="docs/images/badge_obtainium.png" height="48"></a>

- **With [Obtainium](https://github.com/ImranR98/Obtainium)** (recommended):
  tap the badge on your phone, or add
  `https://github.com/yutakobayashidev/yosuga` in Obtainium. It installs the
  latest release and keeps it updated.
- **By hand**: download `yosuga-<version>.apk` from the
  [latest release](https://github.com/yutakobayashidev/yosuga/releases/latest)
  and open it.

Requires Android 8.0 or later. Capturing with the scanner needs Google Play
services; importing from a folder works without them.

### Verify a download

- Package name: `com.yutakobayashi.yosuga`
- SHA-256 of the signing certificate:
  `1C:9A:48:C6:8B:46:28:E4:97:EA:7E:18:22:0C:2F:90:11:27:4C:FC:C1:BB:B5:58:BF:4E:58:64:75:35:24:C5`
- Build provenance:
  `gh attestation verify yosuga-<version>.apk --repo yutakobayashidev/yosuga`

Obtainium shows the certificate hash on the app's page.

## Getting started

1. Open **設定** and choose how to analyze cards: enter the base URL, model
   and API key of an OpenAI-compatible API, or sign in with ChatGPT.
2. On the home screen, tap **撮影** to scan a card, or **フォルダを選ぶ** to
   pick a folder of photos.
3. Open a photo and tap **解析**. Check the fields, then tap **保存**.
4. Optional: in **設定**, choose an address book to sync saved cards to your
   contacts, or use **書き出し** for vCard and CSV.

The app's interface is in Japanese.

## Status

yosuga is in early development. Versions before 1.0.0 may erase saved cards
when the minor version changes (`0.1.x` to `0.2.0`); the release notes say so.
Photos in your folder are never deleted by an update, so cards can be analyzed
again, and cards synced to contacts stay in your contacts.

## Documentation

- [Architecture](docs/architecture.md): modules, data flow and stored data
- [Development](docs/development.md): building from source
- [Testing](docs/testing.md): unit tests, emulator flows and device checks
- [Releasing](docs/releasing.md): how releases are built, signed and published
- [Decision records](docs/adr): why things are the way they are (Japanese)
- [Glossary](GLOSSARY.md): the terms used in the app and the docs (Japanese)

## License

Apache-2.0. See [LICENSE](LICENSE).
