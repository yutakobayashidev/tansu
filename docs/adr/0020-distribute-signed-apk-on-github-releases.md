# ADR 0020: 署名した APK を GitHub Releases で配る

## Status

- Accepted

## Decision Drivers

- いまは debug 署名の APK を adb で入れているだけで、配る仕組みが無い（Issue #113）
- 当面の利用者は開発者ひとりである。審査や掲載情報の用意に手間をかけたくない
- 署名鍵を失うと、同じアプリとして更新を出せなくなる。漏れると、第三者が更新を装える
- SIWC の提供条件（ADR 0009）は、無料・オープンソース・端末内で動くことを前提にしている
- debug 署名からリリース署名に変えると、上書きできず入れ直しになる。保存した名刺は消える

## Context

配る経路ごとの条件を、公式の文書で確かめた（2026-12-05）。

- Google Play: 2023-11-13 より後に作った個人のデベロッパー アカウントは、12 人以上のテスターによる 14 日間のクローズドテストを終えるまで、製品版を出せない。連絡先の権限は Issue #114 の対応が要る
- F-Droid（公式リポジトリ）: Inclusion Policy は、Google Play 開発者サービスのような自由ソフトウェアでない依存を禁じる。yosuga は ML Kit のドキュメントスキャナとバーコード（ADR 0013・0014）に依存しているので、そのままでは載らない
- GitHub Releases: 審査は無い。要るのは署名鍵と、リリースを作る CI である。Obtainium は GitHub Releases を更新元にでき、端末のバージョン名とタグを比べて更新を見つける。APK が 1 個なら、裏で更新できる
- Android のデベロッパー確認: 登録していないパッケージは、認定された端末に入れるときに利用者の追加の設定（advanced flow）が要る。2026-09-30 にブラジル・インドネシア・シンガポール・タイで始まった。無料の限定配布アカウントでパッケージ名と鍵の指紋を登録すれば、50 台までは従来どおり入れられる

保存した名刺は、DB の初期化（#120）で空になっている。署名を変えて入れ直しても、いま失うデータは無い。

## Options Considered

### 配る経路

- Google Play: 更新は確実だが、テスターの確保・連絡先の権限・プライバシーポリシーが要る
- F-Droid（公式リポジトリ）: ML Kit を外した flavor が要り、撮影と QR を失う
- 自前の F-Droid リポジトリ: GitHub Releases と同じ手間に、リポジトリの生成と公開が加わる
- GitHub Releases と Obtainium: 署名鍵と CI だけで済む

### 署名する場所

- 手元のマシンで署名して上げる: 鍵が GitHub に出ないが、リリースのたびに手作業が要る
- CI の Gradle に鍵を渡して署名する: 設定は少ないが、ビルドが実行する依存ライブラリとプラグインのコードから鍵が見える
- CI で、ビルドと署名を別のジョブにする: 鍵を読むジョブは `apksigner` だけを動かす

## Decision

署名した APK を GitHub Releases に置き、更新は Obtainium に任せる。Google Play と F-Droid では配らない。

### 版

- 版は `gradle.properties` の `yosuga.version`（`x.y.z`）だけで決める。`versionName` はその値、`versionCode` は `x * 10000 + y * 100 + z` とする。版を上げれば `versionCode` も増える
- リリースのタグは `v` を付けた同じ値（`v0.1.0`）とする。Obtainium は先頭の `v` を無視して `versionName` と比べる
- 先行版のチャネルは作らない。`0.y.z` の間は、すべての版を開発中の版として扱う（SemVer 2.0.0 の 4 節）。安定版と先行版を分ける必要が出たら、`v0.2.0-alpha.1` のようなタグを GitHub の pre-release として出す形を足す。Obtainium は、pre-release を含めるかをアプリごとに選べる
- 番号の意味は、利用者にとって何が変わるかで決める。アプリには公開 API が無いので、SemVer の上げ方（2.0.0 の 6〜8 節）はそのまま使えない
  - patch（`0.1.z`）: 不具合の修正。保存した名刺はそのまま残る。DB の表は変えない
  - minor（`0.y.0`）: 機能の追加。1.0.0 までは、DB の表を変えてよく、その版への更新で保存した名刺と解析が消える
  - major（`1.0.0`）: 保存した名刺を消さずに更新できることを約束する最初の版。以後は、利用者が持つデータの互換性（DB と、vCard・CSV の書き出しの形）を壊すときにだけ上げる
- 1 つのリリースに置く APK は 1 個（`yosuga-x.y.z.apk`）とする。SIWC を外したビルド（ADR 0006）は置かない

### リリースの CI

`v*` のタグを push すると、`.github/workflows/release.yml` が 3 つのジョブを順に動かす。

- build: 鍵を持たずに `assembleRelease` を実行し、未署名の APK を次のジョブへ渡す。タグが `main` 上のコミットを指すことと、APK の `versionName` がタグと一致することを確かめる
- sign: Environment `release` の鍵で、`scripts/sign-apk` が `apksigner` で署名する。署名した証明書の SHA-256 が、登録した値と一致することを確かめる
- publish: APK に来歴の証明（artifact attestation）を付け、下書きのリリースに APK を付けてから公開する

リリースのワークフローは、Actions のキャッシュを読まない（`cache-mode: none`）。PR の CI が残したキャッシュを、鍵を扱う実行に持ち込まないためである。

### 鍵とリポジトリの設定

- 署名鍵は RSA 4096 ビット、有効期間は 25 年以上とする（Android の公式の推奨）。原本はパスワードマネージャーに置く
- GitHub には Environment `release` の Secret として置く。この Environment は、所有者の承認を求め、`v*` のタグで始まった実行だけに使わせる
- `v*` のタグは、作れるが動かせず消せないルールで守る
- Environment とタグのルールは、`yutakobayashidev/tofu-configuration` で宣言する
- Immutable releases を有効にする。公開したリリースのファイルとタグを変えられなくなる。GitHub の Terraform プロバイダーに対応するリソースが無いので、設定画面で有効にする（yutakobayashidev/tofu-configuration#78）

### APK の中身

- 依存ライブラリの一覧（`dependenciesInfo`）を APK に埋め込まない。Google Play だけが読める形式で、Play では配らない
- R8 による縮小（`isMinifyEnabled`）は無効のままにする。有効にするかは、この ADR の範囲に含めない

## Consequences

- Positive: 審査や掲載情報を用意せずに配れる。SIWC の提供条件（無料・オープンソース・端末内で動く）は変わらない
- Positive: 鍵を読むジョブは Gradle を動かさない。鍵は、承認した実行の `apksigner` にだけ渡る
- Positive: 利用者は、`gh attestation verify` と署名証明書の SHA-256 で、APK がこのリポジトリの CI で作られたことを確かめられる
- Negative: debug 署名の版からは上書きできない。入れ直しになり、アプリ内の名刺と解析の記録は消える。連絡先との同期（ADR 0018）で書き込んだ連絡先は残る
- Negative: 鍵の原本を失うと、同じアプリとして更新を出せない。利用者は入れ直すことになる
- Negative: GitHub Releases には、発見の導線も自動更新の仕組みも無い。利用者は Obtainium を入れるか、自分で APK を入れ直す
- Negative: デベロッパー確認が日本で始まると、登録していないパッケージは入れにくくなる
- Follow-up: 開発者以外に配るときは、Android Developer Console でパッケージ名と鍵の指紋を登録する
- Follow-up: Google Play で配るなら Issue #114 を先に片づけ、この ADR を見直す。F-Droid の公式リポジトリに載せるなら、ML Kit を外した flavor と再現可能なビルドが要る

## Adoption and Exceptions

- 1.0.0 までは、DB を移行しない方針（AGENTS.md）を続ける。entity を変えるときは Room の `version` と minor を上げ、リリースノートに「保存した名刺が消える」と書く。利用者が開発者ひとりで、名刺はフォルダの画像から解析し直せ、連絡先との同期（ADR 0018）を使っていれば内容が連絡先に残るためである
- 1.0.0 からは、entity を変えるときに移行を書く。開発者以外の利用者ができたら、1.0.0 を待たずにこの方針を見直す
- リリースの手順は `docs/releasing.md` に置く。鍵の作り方と登録の手順もそこに書く
- 手元で署名した APK を自分の端末に入れるときも、`scripts/sign-apk` を使う。CI と同じ検査（zipalign と証明書の照合）を通る

## 参考

2026-12-05 に照合した。

- [Sign your app](https://developer.android.com/studio/publish/app-signing)（鍵の有効期間、鍵を失ったときの扱い）、[apksigner](https://developer.android.com/tools/apksigner)
- [App testing requirements for new personal developer accounts](https://support.google.com/googleplay/android-developer/answer/14151465)
- [F-Droid Inclusion Policy](https://f-droid.org/docs/Inclusion_Policy/)
- [Android developer verification](https://developer.android.com/developer-verification)、[Limited distribution](https://developer.android.com/developer-verification/guides/limited-distribution)
- [Immutable releases](https://docs.github.com/en/code-security/concepts/supply-chain-security/immutable-releases)、[Artifact attestations](https://docs.github.com/en/actions/how-tos/secure-your-work/use-artifact-attestations/use-artifact-attestations)、[Deployments and environments](https://docs.github.com/en/actions/reference/workflows-and-actions/deployments-and-environments)、[`cache-mode`](https://docs.github.com/en/actions/reference/workflows-and-actions/workflow-syntax)
- [zizmor: cache-poisoning](https://docs.zizmor.sh/audits/)
- Obtainium Wiki: [How Apps are Tracked](https://wiki.obtainium.imranr.dev/app_tracking/)、[App Sources](https://wiki.obtainium.imranr.dev/sources/)
