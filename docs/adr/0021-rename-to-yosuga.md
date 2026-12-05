# ADR 0021: アプリの名前を yosuga にし、パッケージ名を `com.yutakobayashi.yosuga` にする

## Status

- Accepted

## Decision Drivers

- パッケージ名と署名鍵は、最初のリリース（ADR 0020）で固定される。あとから変えると別のアプリになり、利用者は入れ直すことになる
- 開発者が主に使うドメインは `yutakobayashi.com` である。これまでのパッケージ名 `dev.yutakobayashi.tansu` は `yutakobayashi.dev` に対応していた
- これまでの名前「tansu」には、同名の OSS（Kafka 互換のメッセージブローカー）と、同名の Android・iOS アプリがある
- まだ一度もリリースしていない。保存した名刺も DB の初期化（#120）で空になっている。変えて失うものが無い

## Options Considered

- 名前もパッケージ名も変えない: 作業は無いが、主に使っていないドメインと、衝突のある名前が固定される
- パッケージ名のドメインだけを変える: 名前の衝突が残る
- 名前とパッケージ名を、リリースの前にまとめて変える

名前の候補は、古い和語で、人とのつながりか、しまう道具を表すものから選んだ。tsuzura（葛籠）・yorube（寄る辺）・hakoseko（筥迫）・nanori（名乗り）などを比べ、開発者の好みで yosuga を選んだ。

## Decision

- アプリの名前を「yosuga」にする。「よすが（縁・寄す処）」は、頼りにする人やもの、手がかりを表す。名刺は、会った人を思い出し、連絡を取るための手がかりである
- パッケージ名（`applicationId` と `namespace`）を `com.yutakobayashi.yosuga` にする
- リポジトリを `yutakobayashidev/yosuga` にする。変更は `yutakobayashidev/tofu-configuration` で宣言する
- コードと文書の中の名前を、すべて置き換える。Gradle のプロパティは `yosuga.siwc`・`yosuga.version`、リリースの APK は `yosuga-x.y.z.apk` になる
- 過去の ADR の中の名前も置き換える。判断の内容は変えていないので、Superseded にはしない

## Consequences

- Positive: 固定される識別子が、主に使うドメインと、選び直した名前に揃う
- Negative: 「yosuga」にも同名のものがある。Web サービス「YOSUGA」、株式会社YOSUGA、アニメ『ヨスガノソラ』である。名刺や連絡先の分野ではないが、検索では埋もれる。商標の登録は調べていない
- Negative: これまでの版（`dev.yutakobayashi.tansu`）とは別のアプリになる。端末では古い版を消して入れ直す。API キー・サインイン・フォルダの選択は設定し直す
- Negative: 撮影した画像のファイル名の接頭辞が `tansu-` から `yosuga-` に変わる。フォルダに残っている `tansu-` の画像は、これまでどおり読める
- Follow-up: 開発者以外に配る前に、商標（第 9 類・第 42 類）を J-PlatPat で確かめる

## Adoption and Exceptions

- GitHub は、変更前のリポジトリの URL を新しい URL に転送する。手元の clone の remote は、各自で付け替える
- Issue と PR の番号は変わらない
