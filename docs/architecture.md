# Architecture

yosuga turns photos of business cards into contacts. It reads the images in a
folder the user chose, sends each one to a language model, lets the user review
what the model read, and saves the confirmed cards. Saved cards can be exported
as vCard 4.0 or CSV and written to the device's contacts.

This page describes how the code is organized and how data moves through it.
The reasons behind each choice are in the [ADRs](adr/README.md); the terms are
defined in [GLOSSARY.md](../GLOSSARY.md).

## What the app talks to

Everything runs on the device. There is no yosuga server: the only network
traffic is the analysis request to the model provider the user configured, and
the sign-in to ChatGPT when that method is chosen.

```mermaid
flowchart LR
  user([User])
  subgraph device[Android device]
    yosuga[yosuga]
    folder[(Folder chosen via SAF)]
    scanner[ML Kit document scanner<br/>and barcode scanner]
    contacts[(Contacts provider)]
    davx[DAVx⁵]
    share[Other apps<br/>via share sheet]
  end
  byo[OpenAI-compatible API<br/>Chat Completions]
  chatgpt[ChatGPT<br/>sign-in and Responses API]
  carddav[(CardDAV server)]

  user --> yosuga
  yosuga <-->|read images, save captures| folder
  yosuga -->|capture, read QR codes| scanner
  yosuga -->|one request per analysis| byo
  yosuga -->|one request per analysis| chatgpt
  yosuga -->|write cards as contacts| contacts
  yosuga -->|vCard, CSV, images| share
  contacts --- davx
  davx <--> carddav
```

| Outside party | Used for | Decision |
| --- | --- | --- |
| Folder (Storage Access Framework) | Source of business-card images; captures are saved here | ADR 0002, 0014 |
| ML Kit document scanner | Capturing a card, up to two pages for front and back | ADR 0014 |
| ML Kit barcode scanner | Reading QR codes on the device before sending the image | ADR 0013 |
| OpenAI-compatible API | Analysis with the user's own API key (BYO) | ADR 0001, 0007 |
| ChatGPT | Analysis with the user's ChatGPT plan (SIWC) | ADR 0001, 0009 |
| Contacts provider | One-way sync of saved cards into an address book that DAVx⁵ syncs to CardDAV | ADR 0018 |

## Modules

The build has three Gradle modules. `app` depends on `siwc` only when the
Gradle property `yosuga.siwc` is `true`; a build with the flag off contains no
SIWC code, screens or strings (ADR 0006).

```mermaid
flowchart TD
  app[app<br/>UI, data, domain, export]
  siwc[siwc<br/>Sign in with ChatGPT,<br/>Responses API client]
  core[analysis-core<br/>AnalysisClient, AuthMethod,<br/>prompt and schema]

  app --> core
  app -.->|only with yosuga.siwc=true| siwc
  siwc --> core
```

| Module | Contents |
| --- | --- |
| `analysis-core` | The `AnalysisClient` and `AuthMethod` interfaces, the failure categories, and the prompt and JSON schema shared by every client (`CardReading`). Plain Kotlin, no Android UI. |
| `siwc` | The OAuth sign-in (loopback redirect, Custom Tabs), token storage and refresh, ID token verification, revocation, and `ResponsesAnalysisClient`. |
| `app` | Everything else. The source sets `siwcEnabled` and `siwcDisabled` hold the two versions of the wiring that registers auth methods and the SIWC settings UI. |

## Inside `app`

`app` is one module split into packages by layer. Dependencies point downward:
screens call repositories, repositories use the domain types, and the domain
depends on nothing in Android.

```mermaid
flowchart TD
  subgraph ui[ui — Compose screens and ViewModels]
    home[home]
    review[review]
    detail[detail]
    duplicates[duplicates]
    settings[settings]
    exportui[export]
  end

  subgraph data[data — repositories and device access]
    folderrepo[folder<br/>FolderRepository]
    analysis[analysis<br/>AnalysisRunner, AnalysisQueue]
    cardrepo[card<br/>CardRepository, DuplicateFinder,<br/>Room database]
    auth[auth<br/>AuthMethodSelection]
    byosettings[settings<br/>ByoSettingsRepository]
    contactsync[contacts<br/>ContactsSync]
    qr[qr]
    capture[capture]
  end

  export[export<br/>CardExporter, VCardWriter, CsvWriter]
  domain[domain<br/>Card, Candidate, Analysis,<br/>DuplicateDetection]

  ui --> data
  ui --> export
  analysis --> cardrepo
  analysis --> auth
  analysis --> qr
  folderrepo --> cardrepo
  contactsync --> cardrepo
  export --> cardrepo
  auth --> byosettings
  data --> domain
  export --> domain
```

There is no dependency injection framework. `AppContainer` in
`YosugaApplication.kt` builds each shared object lazily, once per process, and
ViewModels take what they need from it. Navigation uses Navigation 3; the
destinations are the `NavKey`s in `NavigationKeys.kt`: `Home`, `Review`,
`SavedImages`, `ImageDetail`, `EditCard`, `Duplicates` and `Settings`.

| Package | Responsibility |
| --- | --- |
| `domain` | Types and rules with no Android dependency: `Card`, `Candidate`, `Analysis` and its status, `Uid`, duplicate detection and the kanji variant table. |
| `data.folder` | Lists the folder through SAF, caches each file's content hash, imports images, saves captures and deletes originals. |
| `data.analysis` | `AnalysisRunner` runs one analysis and records the outcome. `AnalysisQueue` imports and analyzes images one at a time, independent of any screen (ADR 0015). `ChatCompletionsAnalysisClient` is the BYO client. |
| `data.card` | `CardRepository` owns the Room database and the copied image files. `DuplicateFinder` looks for saved cards of the same person. |
| `data.auth`, `data.settings` | The chosen auth method, the BYO settings and the encrypted API key. |
| `data.qr`, `data.capture` | Wrappers around the ML Kit barcode and document scanners, and the vCard / MECARD parser for QR contents. |
| `data.contacts` | Writes saved cards to the contacts provider and tracks what it last wrote. |
| `export` | Builds vCard 4.0 and CSV from saved cards. |
| `ui.*` | One package per screen, each with a screen composable and a ViewModel. `ui.edit` edits a saved card. |

## From image to saved card

An image is identified by the SHA-256 of its bytes (`ContentHash`), not by its
file name. Importing copies the file into app storage unchanged, so the saved
card always has the picture it was read from (ADR 0003). Identity is exact:
the same file under two names is one image and is sent once, while a second
photo of the same card, or the same photo re-encoded or resized, is a
different image and is analyzed again. Recognizing that two images show the
same person is the job of duplicate detection, which compares what was read
from the cards, not the pictures (ADR 0019).

### Two ways in

The scanner is the way yosuga is meant to be used. The folder is where the
photos live, and it doubles as a second way in for photos that already exist.
The two share everything after the image is in the folder, but they are not
equal:

| | Scanner (primary) | Photos already in the folder (secondary) |
| --- | --- | --- |
| Who makes the file | yosuga, from the document scanner's output | Another app or the user |
| Framing | Cropped and straightened to the card | Whatever the photo is |
| Front and back | Paired when two pages are scanned in one capture, or when a back is scanned later for an image (ADR 0014, 0016) | Never paired. Each file is one single-sided image |
| When it is sent | Right after capture, if analysis is set up (ADR 0015) | Only when the user asks: one image, or all unprocessed (ADR 0022) |
| Needs Google Play services | Yes | No |

A consequence of the third row: a front and a back that sit in the folder as
two separate photos are two images with two analyses, and the back yields its
own candidate. yosuga does not try to guess pairs from file names or
timestamps, and there is no control for choosing an existing file as a back.
To get one card from both sides, scan the back from the image's screen; the
scan is saved next to the front and the two are analyzed together.

```mermaid
sequenceDiagram
  actor User
  participant Review as ReviewViewModel
  participant Queue as AnalysisQueue
  participant Folder as FolderRepository
  participant Runner as AnalysisRunner
  participant Client as AnalysisClient
  participant Cards as CardRepository
  participant Sync as ContactsSync

  User->>Review: analyze an image
  Review->>Queue: enqueue(documentUri)
  Queue->>Folder: import
  Folder->>Cards: copy the file, add source image
  Queue->>Runner: run(contentHash)
  Runner->>Cards: status = Analyzing
  Runner->>Runner: read QR codes on the device
  Runner->>Client: analyze(front, back)
  Note over Client: one HTTP request,<br/>no automatic retry
  Client-->>Runner: cards read, or a failure category
  Runner->>Cards: record candidates and provenance,<br/>status = AwaitingReview
  Review->>Cards: load candidates,<br/>find saved cards of the same person
  User->>Review: edit, confirm or reject, choose how to merge
  Review->>Cards: completeReview
  Cards-->>Sync: revision changed
  Sync->>Sync: write to the contacts provider
```

Points that shape this flow:

- **Analyses run in a queue.** The review screen, continuous capture and the
  home screen's "analyze all unprocessed" button all enqueue; `AnalysisQueue` imports the image and runs one analysis at a time in
  an application-wide scope. Leaving the screen does not stop it, and the
  result waits as `AwaitingReview` (ADR 0015).
- **The queue stops when the next image would fail the same way.** A usage
  limit, an authentication failure or a missing setting does not depend on the
  image, so the queue drops the images still waiting instead of sending them.
  A failure that belongs to one image (network, unreadable image, malformed
  response) does not stop it (ADR 0022).
- **One request per analysis.** `AnalysisClient.analyze` sends at most one HTTP
  request and never retries on its own. A retry is the user running a failed
  analysis again. The one exception is a request that was never sent: the
  queue sends it later, because nothing reached the provider (ADR 0023).
- **The runner does not know the auth method.** It asks an
  `AnalysisClientProvider` for a client. BYO returns a Chat Completions client,
  SIWC a Responses API client; both use the prompt and schema in
  `analysis-core` (ADR 0007).
- **QR codes win.** QR codes are read on the device and laid over what the
  model returned, because they carry exact values (ADR 0013).
- **Two-sided cards are one analysis.** A front and its back are sent in one
  request, and the result belongs to the front image (ADR 0014). Only the
  scanner makes a pair; see "Two ways in" below.
- **Nothing is saved without review.** The model's output is stored as
  candidates. Only `completeReview` turns candidates into cards.
- **Duplicates are suggested, never merged automatically.** The review screen
  shows saved cards that look like the same person and the user decides
  (ADR 0019).
- **Provenance is recorded.** Each analysis and card keeps the model name, the
  prompt and schema version, and the time (ADR 0017).

### Analysis status

Each front or single-sided image has exactly one analysis, and it is always in
one of five states. The back of a two-sided card has none: it is imported as a
source image so its file is kept, but it is only ever sent together with its
front, and the folder list hides it. Zero candidates is a successful result
("no cards found"), not a failure.

```mermaid
stateDiagram-v2
  [*] --> NotAnalyzed: image imported
  NotAnalyzed --> Analyzing: run
  Analyzing --> AwaitingReview: cards read (0 or more)
  Analyzing --> Failed: failure category
  Analyzing --> Failed: process ended (on next start)
  Failed --> Analyzing: run again
  AwaitingReview --> Completed: review completed
  AwaitingReview --> Analyzing: analyze again
  Completed --> Analyzing: analyze again
```

What keeps an analysis from getting stuck in `Analyzing`:

- **Cancellation and exceptions.** `AnalysisRunner` writes the status under
  `NonCancellable`, so a cancelled coroutine or an unexpected exception still
  records `Failed`.
- **Process death.** `NonCancellable` cannot help when Android kills the
  process. Every time the database is opened, `FailInterruptedAnalyses` turns
  any analysis left in `Analyzing` into `Failed`, so it can be run again.

What a second analysis does to the first one's results. "Analyze again" runs
when a back is added to a card or when the user asks for it from the image
detail (ADR 0016). In both cases the earlier result stays until a new one
replaces it:

- **From `AwaitingReview`.** The unreviewed candidates are kept while the new
  run is in flight and are replaced only when it records a result. If the new
  run fails, the image is `Failed` and the review screen offers two ways on:
  run it again, or go back to the earlier candidates, which do not include the
  added back (`CardRepository.restorePreviousResult`).
- **From `Completed`.** Saved cards are not touched by the run. They are
  replaced only when the user completes the review of the new result, and a
  card that matches an old one keeps its `UID`, its first-saved time and its
  merged photos (ADR 0017, 0019). If the new run fails, the saved cards stay
  and the folder list keeps showing the image as completed; the image detail
  says the re-analysis did not finish and offers to run it again.

A saved card can be edited by hand (ADR 0024). The card remembers the names of
the fields that were changed (`card.edited_fields`). When a re-analyzed card
inherits that card's `UID`, the edited values are kept by default, and the
review screen lists each edited field whose new reading differs so the user
can pick either value. A field stays marked as edited only while its edited
value is kept.

Candidates can therefore exist under a `Failed` analysis. They are not shown
until the user restores them.

### Background work and process restarts

`AnalysisQueue` is backed by WorkManager (ADR 0023). Each image is one unit of
work, saved by WorkManager before it runs, with a "network connected"
constraint. Work therefore continues after the app is closed, waits while the
device is offline, and resumes when the process is started again. A mutex in
the process keeps the units running one at a time.

What happens to an image depends on whether the request can have reached the
provider:

| Situation | Request reached the provider? | What happens |
| --- | --- | --- |
| Still waiting when the process ended | No | Resumes automatically |
| Offline, or the connection could not be opened (`NotSent`) | No | Status goes back to `NotAnalyzed`; the work waits for the network and runs again, up to five times |
| Response lost after the request was sent (`Network`) | Maybe | `Failed`; the user runs it again |
| Process ended while the analysis was running | Maybe | `Failed` on the next start; the user runs it again |

`NotSent` is told apart from `Network` by the interceptor in `AnalysisHttp`
that counts attempts: a network interceptor runs only after the connection is
open, so a failure with a count of zero means nothing was sent.

WorkManager re-runs work that was interrupted, which would send a second
request. `BackgroundAnalysis` prevents that with a marker: it records the
work's id before starting and removes it when the analysis returns. If the
marker is already there when the work starts, an earlier run was interrupted
after it may have sent the request, so the work finishes as a failure without
sending anything.

The reasons for failures are kept in memory only. After a restart the image is
`Failed` but the review screen can no longer say why.

## Stored data

All structured data is in one Room database. Until 1.0.0 it has no
migrations: a schema change raises the version and the database is recreated
(see AGENTS.md).

```mermaid
erDiagram
  source_image ||--o| analysis : "has one, unless it is a back"
  analysis ||--o{ candidate : "awaiting review"
  source_image ||--o{ card : "was read from"
  card ||--o{ card_merged_image : "also keeps"
  source_image ||--o{ card_merged_image : "kept by"

  source_image {
    string content_hash PK
    string copied_file
  }
  analysis {
    string source_image PK
    enum status
  }
  candidate {
    string source_image PK
    int position PK
  }
  card {
    string uid PK
    string source_image FK
    list edited_fields
  }
  card_merged_image {
    string uid PK
    string source_image PK
  }
  two_sided_card {
    string front_image PK
    string back_image
  }
  kept_separate {
    string first_uid PK
    string second_uid PK
  }
  folder_image_hash {
    string document_uri PK
    long last_modified
    long size
    string content_hash
  }
  contact_sync {
    string uid PK
    string fingerprint
    string state
  }
```

Four tables deliberately have no foreign keys, because their rows must outlive
the rows they describe:

- `two_sided_card` pairs a front with its back from the moment of capture,
  before either is imported.
- `folder_image_hash` caches hashes of files in the folder so the list does not
  re-read every image. An entry is reused only while the file's last-modified
  time and size are unchanged; otherwise the file is hashed again.
- `kept_separate` remembers pairs the user said are different people.
- `contact_sync` remembers what was written to contacts, so a contact can be
  removed after its card is deleted.

Deleting a source image cascades to its analysis and candidates. A source image
cannot be deleted while a card or a merged-image link still points at it.

Other storage:

| What | Where |
| --- | --- |
| Copies of imported images | `files/source-images/`, named by content hash |
| Export files and shared image copies | `cache/exports/`, handed out through a `FileProvider` |
| BYO endpoint, model and API key | SharedPreferences; the key is encrypted with an AES key in the Android Keystore |
| SIWC tokens | SharedPreferences, encrypted with an AES-256-GCM key in the Android Keystore |
| Chosen folder, auth method, sync target | SharedPreferences |

## Authentication methods

An `AuthMethod` is an `AnalysisClientProvider` with an id and a readiness flag.
`AuthMethodSelection` holds the registry of methods compiled into the build and
the one the user chose, and is itself the provider that `AnalysisRunner` uses.

```mermaid
classDiagram
  class AnalysisClientProvider {
    <<interface>>
    analysisClient() AnalysisClient?
  }
  class AuthMethod {
    <<interface>>
    id String
    isReady StateFlow~Boolean~
  }
  class AnalysisClient {
    <<interface>>
    model String?
    analyze(images) AnalysisClientResult
  }
  AnalysisClientProvider <|-- AuthMethod
  AuthMethod <|.. ByoAuthMethod
  AuthMethod <|.. SiwcAuthMethod
  AnalysisClientProvider <|.. AuthMethodSelection
  AuthMethodSelection o-- AuthMethod
  AnalysisClient <|.. ChatCompletionsAnalysisClient
  AnalysisClient <|.. ResponsesAnalysisClient
  ByoAuthMethod ..> ChatCompletionsAnalysisClient : creates
  SiwcAuthMethod ..> ResponsesAnalysisClient : creates
```

Every client reports failures as one of the `AnalysisFailure` categories. The
UI chooses its message from the category alone, so adding an auth method does
not change the review screen.

## Export and contacts

Export and contact sync both read saved cards from `CardRepository`; neither
changes them.

- **Export** (`export`): `CardExporter` writes vCard 4.0 or CSV into the cache
  directory and shares the file. A vCard embeds a reduced `PHOTO` only when the
  image produced a single candidate; CSV refers to the image by
  `photo_sha256` (ADR 0004).
- **Contacts** (`data.contacts`): `ContactsSync` runs at startup and whenever
  `CardRepository.revision` changes. It writes each card into the address book
  the user chose and stores a fingerprint of what it wrote. The sync is
  one-way (ADR 0018), and it never overwrites silently:
  - A contact **edited on the contacts side** is left as it is, also when the
    card changes in yosuga afterwards. yosuga compares the contact with the
    fingerprint of what it last wrote; if they differ, it skips the contact
    and the settings screen shows how many were skipped. The user can then
    choose to overwrite them with yosuga's content.
  - A contact **deleted on the contacts side** is not created again.
  - A card **deleted in yosuga** removes its contact, unless that contact was
    edited on the contacts side.

## Testing seams

`AppContainer` exposes two overrides used by debug-build end-to-end tests:
`analysisClientOverride` replaces the auth method with a client that sends no
HTTP, and `qrCodeScannerOverride` replaces ML Kit on devices without Google
Play services. Repositories take their dispatcher and clock as constructor
parameters, so unit tests run them on Robolectric without real time or threads.
How to run each kind of test is in [testing.md](testing.md).

## Build and release

The Android SDK, JDK and tools come from the Nix dev shell (`flake.nix`).
Releases are signed APKs on GitHub Releases, built by
`.github/workflows/release.yml` from a `v*` tag; the app version is the single
property `yosuga.version` (ADR 0020 and [releasing.md](releasing.md)).
