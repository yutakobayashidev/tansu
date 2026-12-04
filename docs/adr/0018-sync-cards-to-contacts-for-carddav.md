# ADR 0018: 名刺を Android の連絡先に書き込み、CardDAV との同期は DAVx⁵ に任せる

## Status

- Proposed（[実験 0002](../experiments/0002-contacts-sync-via-davx5.md) で前提を確かめてから Accepted にする）

## Decision Drivers

- 保存した名刺は、アプリを消すと失われる。Android の自動バックアップは使わない（資格情報を外に出さないため）。アプリの外にも名刺を残したい
- 利用者は自前の CardDAV サーバーを使う。名刺を連絡先として、ほかの端末でも使いたい
- アプリに、サーバーの URL・パスワード・同期の状態管理を持たせたくない
- 同じ名刺を何度書き出しても、同期先で同じ人が 2 件にならないこと（ADR 0017 の `UID` の安定）
- 利用者が連絡先アプリやほかの端末で編集した内容を、黙って上書きしないこと

## Context

2026-12-04 に、一次情報で次を確かめた（静的な読解で、実機では未確認）。

- Android の Contacts Provider は、`WRITE_CONTACTS` を持つアプリが、ほかのアプリのアカウントに raw contact を挿入することを妨げない。sync adapter でない呼び出しが書くと `DIRTY=1` になり、削除は `DELETED=1` の印になる（AOSP `ContactsProvider2.java`、`ContactsContract.RawContacts` の Javadoc）
- DAVx⁵ はアドレス帳ごとに、種別 `at.bitfire.davdroid.address_book` のアカウントを作る。アカウント名は表示名から作られ、変わりうる（davx5-ose `LocalAddressBookStore.kt`）
- DAVx⁵ は `DIRTY` の raw contact を、作ったアプリを問わずアップロードする。vCard の `UID` は raw contact の `SYNC1` 列から読み、空のときだけ新しく作る。ファイル名は `<UID>.vcf` になる（`ContactsSyncManager.kt`、`DavUtils.kt`、`AddressContract.kt`）。これは DAVx⁵ の内部実装で、ほかのアプリ向けに保証された契約ではない
- DAVx⁵ がサーバーから取り込むときは、同じ raw contact を更新し、自分が扱う種類のデータ行を入れ直す。raw contact の `_ID` はふつう変わらないが、アドレス帳の作り直しなどで変わる
- DAVx⁵ が vCard に写すのは、氏名（ふりがなを含む）・組織・役職・電話・メール・住所・ウェブサイト・メモ・写真などである。`SOCIALPROFILE` には対応していない
- 読み取り専用のアドレス帳に書いた連絡先は、次の同期で DAVx⁵ が取り消す
- Google Play は、連絡先への広いアクセスを 2027-01-27 発効の改定で制限する。当面は自分用で、Play では配らない

## Options Considered

- アプリが CardDAV を直接話す: DAVx⁵ が要らないが、認証・ETag による競合の検出・再送・資格情報の保管を作ることになる。名刺は端末の連絡先に出ない
- 連絡先アプリに 1 件ずつ渡す（`ACTION_INSERT`）: 権限が要らないが、1 件ごとに利用者の操作が要り、更新も重複の防止もできない
- vCard を書き出して、利用者が取り込む: 今もできる。更新のたびに手作業になり、重複する
- 連絡先に書き込み、同期は DAVx⁵ に任せる

## Decision

### 範囲

- 設定で、同期先のアドレス帳（DAVx⁵ のアドレス帳のアカウント）を 1 つ選べるようにする。選ばなければ、何も書き込まない
- 同期は tansu から連絡先への一方向とする。連絡先やサーバーで編集された内容を、tansu に取り込まない
- 既定では無効にする。有効にするとき、連絡先の読み取りと書き込みの権限を求める

### 書き込み

- 名刺 1 件を raw contact 1 件にする。対応は名刺の `UID` で取り、raw contact の `SYNC1` に名刺の `UID`（`urn:uuid:` を除いた UUID）を入れて挿入する。DAVx⁵ がその値を vCard の `UID` として上げる。raw contact の `_ID` は覚えない。毎回、アカウントと `SYNC1` で探す
- `SOURCE_ID`・`SYNC2`〜`SYNC4` は書かない。`CALLER_IS_SYNCADAPTER` は付けない。DAVx⁵ がアップロード済みと誤認したり、変更が同期に伝わらなかったりするためである
- 名刺を保存・置き換えしたときに挿入か更新を、名刺を削除したときに削除を行う。削除は印を付けるだけにし、サーバーからの削除は DAVx⁵ に任せる
- データ行への写し方は vCard の書き出し（ADR 0004・0008・0010・0011・0012）に合わせる
  - `FN`・`N`: 氏名
  - `fn_alt`（別の文字での氏名）: 連絡先には、氏名の別表記をそのまま持つ列が無い（あるのは、ふりがなとニックネームである）。どの列に入れると vCard に残るかを実験で確かめてから決める
  - `ORG`・`org_unit`・`TITLE`: 組織
  - `tel`・`tel_cell`・`fax`: 電話（勤務先・携帯・勤務先 FAX）
  - `EMAIL`・`ADR`・`NOTE`
  - `URL`: ウェブサイト。SNS は、URL にできるものだけをウェブサイトとして書く（ADR 0011 の規則）。DAVx⁵ が `SOCIALPROFILE` を運ばないためである
  - `PHOTO`: 名刺画像の縮小版。書き出しと同じ条件（候補が 1 件のとき）で付ける
- 1 件ずつ、1 つのバッチ（`applyBatch`）で書く。写真は `RawContacts.DisplayPhoto` に書く

### 利用者の編集を上書きしない

- tansu が最後に書いた内容の要約（ハッシュ）を、名刺ごとにアプリ内に覚える
- 更新の前に、raw contact の今の内容から同じ要約を求める。覚えた値と違えば、連絡先側で編集されているので、上書きせずにその名刺の同期を止め、利用者に知らせる。利用者は「tansu の内容で上書きする」か「連絡先の内容を残す」を選ぶ
- raw contact が無くなっていたら（利用者かサーバーが削除した）、作り直さない。その名刺は同期しない状態にする

### 失敗と状態

- 同期先のアカウントが無くなった・権限が無い・DAVx⁵ が無いときは、名刺の保存は妨げず、同期だけを止めて設定画面で知らせる
- 書き込みは名刺の保存とは別に、解析の列（ADR 0015）と同じくアプリのスコープで行う。失敗しても、次の起動か次の保存でやり直す

## Consequences

- Positive: 名刺が端末の連絡先とサーバーに残る。アプリを消しても、名刺の内容は失われない
- Positive: tansu はサーバーの資格情報を持たない。サーバーの種類を問わない
- Positive: 同じ名刺は同じ `UID` で上がるので、作り直しても同期先で増えない（ADR 0017）
- Negative: DAVx⁵ が要る。`SYNC1` の使い方は DAVx⁵ の内部実装に頼っており、変わると `UID` の対応が崩れる。実験の手順を残し、DAVx⁵ の版を上げたら確かめ直す
- Negative: 連絡先の読み取りと書き込みの権限が要る。Play で配るなら、2027 年のポリシー改定への説明が要る
- Negative: SNS のハンドル・`org_alt`・解析の由来は、連絡先には運べない。名刺画像の原本も運べない（運ぶのは縮小版だけ）。アプリを消したあとに連絡先から tansu へ戻す手段は作らない
- Negative: 一方向なので、連絡先側の編集は tansu に戻らない。編集された名刺は、利用者が選ぶまで同期が止まる

## Adoption and Exceptions

- 本 ADR は、実験 0002 の結果で次を確かめてから Accepted にする。成り立たないものがあれば、本 ADR を書き直す
  - ほかのアプリが挿入した raw contact を、DAVx⁵ がアップロードすること
  - `SYNC1` に入れた値が、vCard の `UID` とファイル名になること
  - tansu が更新・削除した内容が、サーバーに伝わること
  - `READ_CONTACTS` があれば、DAVx⁵ のアドレス帳のアカウントを列挙できること
  - `fn_alt` と SNS を、どのデータ行に入れると vCard に残るか
- 一括の作り直し（ADR 0017）を作るときは、上の「利用者の編集を上書きしない」の規則をそのまま使う

## 参考

- AOSP ContactsProvider `ContactsProvider2.java`（`insertRawContact`・`markRawContactAsDeleted`）、`ContactsContract.RawContacts` の Javadoc
- Android Developers: [Contacts Provider](https://developer.android.com/identity/providers/contacts-provider)（バッチの書き込み、楽観ロック）
- davx5-ose（2026-12-03 の main）: `ContactsSyncManager.kt`、`SyncManager.kt`、`DavUtils.kt`、`LocalAddressBookStore.kt`、`synctools` の `AddressContract.kt`・`RawContactHandler.kt`
- [DAVx⁵ manual](https://manual.davx5.com/): Technical information（Supported fields）、Accounts & collections、Integration
- Google Play: [Developer Program Policy の変更予告](https://support.google.com/googleplay/android-developer/answer/9888170)
