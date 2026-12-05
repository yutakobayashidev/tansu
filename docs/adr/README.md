# Architecture Decision Records

このディレクトリには、yosuga の実装を長期的に拘束する技術判断を記録します。

## 運用

- 1判断につき1ファイルを使う
- ファイル名は `NNNN-short-decision-name.md` とする
- 合意前は `Proposed`、採用後は `Accepted` とする
- 判断を変更するときは過去の記録を書き換えず、新しい ADR から `Superseded` にする
- 実装や設定を変更するときは、関連 ADR も同じ変更で更新する
- 用語は [GLOSSARY.md](../../GLOSSARY.md) に従う

## 一覧

| ADR | Status | Decision |
|---|---|---|
| [0001](0001-dual-auth-byo-first-with-flagged-chatgpt-sign-in.md) | Accepted（認証インターフェースの形は 0007 で置換） | 両対応。BYO を先行出荷し、SIWC は機能フラグで隔離 |
| [0002](0002-select-image-folder-via-saf.md) | Accepted | 名刺画像フォルダは SAF で指定する |
| [0003](0003-extract-all-cards-and-keep-original-images.md) | Accepted（入力は 0014 で表と裏の組にも拡張） | 1画像を解析して N 件の候補を全件扱い、画像は無加工で複製保持する |
| [0004](0004-export-vcard4-and-csv-with-conditional-photo.md) | Accepted（CSV ヘッダは 0008 で置換） | 出力は vCard 4.0 + CSV とし、PHOTO は候補が1件のときだけ縮小版を埋め込む。CSV は `photo_sha256` で画像を参照する |
| [0005](0005-delete-saved-cards-in-v1.md) | Accepted | 保存済み名刺の削除を v1 に含める。最後の 1 件を消すと複製も削除し、原本は残す |
| [0006](0006-siwc-feature-flag-via-gradle-property.md) | Accepted（既定値は 0009 で変更） | SIWC の機能フラグは `buildConfig = false` のまま Gradle property で SIWC モジュールの組み込みを切り替える |
| [0007](0007-auth-method-provides-analysis-client.md) | Accepted | 認証方式ごとに資格情報を束ねた解析クライアントを提供する。SIWC は Responses API、BYO は Chat Completions |
| [0008](0008-keep-alternate-script-name-as-second-fn.md) | Accepted（CSV ヘッダは 0010 で置換） | 別の文字で併記された氏名を `fn_alt` として残し、vCard では同じ `ALTID` の 2 つ目の `FN`、CSV では `fn_alt` 列に出す |
| [0009](0009-enable-siwc-by-default.md) | Accepted | SIWC を既定で有効にする（`yosuga.siwc=true`）。フラグは残し、認証方式の既定は API キーのまま。ボタンはロゴなし |
| [0010](0010-split-phone-kinds-and-org-unit.md) | Accepted（CSV ヘッダは 0011 で置換） | 電話番号を携帯（`TEL;TYPE=cell`）・FAX（`TEL;TYPE=work,fax`）・その他に分け、部署を `ORG` の単位として持つ。CSV に `org_unit`・`tel_cell`・`fax` 列を加える |
| [0011](0011-multiple-urls-and-social-profiles.md) | Accepted（CSV ヘッダは 0012 で置換） | URL を複数持ち、SNS を `social`（サービス名と印字どおりの値）として分ける。ハンドルの URL は書き出すときに規則で組み立て、`SOCIALPROFILE` と `URL` に出す |
| [0012](0012-rfc3986-links-and-alternate-org-name.md) | Accepted | 印字された URL は書き出すときに RFC 3986 の URI にする（スキームの無い書き方は DNS 名として正しいときだけ `https://` を補う）。組織名の別表記を `org_alt` として残す |
| [0013](0013-read-qr-codes-on-device-and-prefer-them.md) | Accepted | 名刺の QR コードを端末内（ML Kit）で読み、連絡先は同じ人の候補に重ねて QR の値を優先する。URL は候補が 1 件のときだけ足す |
| [0014](0014-capture-with-document-scanner-and-two-sided-cards.md) | Accepted | ML Kit のドキュメントスキャナで撮影を内蔵し、最大 2 ページを表と裏の組として 1 回の要求で解析する |
| [0015](0015-continuous-capture-with-background-analysis.md) | Accepted（列が止まる条件は 0022、列を動かす場所は 0023 で置換） | 解析の設定があれば、撮影した名刺を撮影の操作として裏で 1 枚ずつ解析し、すぐ次のスキャナを開く。結果はあとで一覧から確認して保存する |
| [0016](0016-delete-image-completely-and-add-back-later.md) | Accepted（解析し直せる場面は 0024 で拡大） | 「写真ごと削除」で、フォルダの画像（両面なら表と裏）と名刺・解析・複製をまとめて消せる。片面の画像に、スキャナで裏を後から追加して解析し直せる。保存済みの名刺は、確認して保存した時点で置き換える |
| [0017](0017-record-analysis-provenance-for-regeneration.md) | Accepted | 解析の由来（モデル名・指示文とスキーマの識別子・時刻）を解析と名刺に記録する。解析し直した名刺の `UID` は、氏名の一致に加え、対応が 1 通りに決まるときも引き継ぐ。一括で作り直す機能は作らない |
| [0018](0018-sync-cards-to-contacts-for-carddav.md) | Accepted | 名刺を DAVx⁵ のアドレス帳のアカウントに連絡先として書き込み、CardDAV との同期は DAVx⁵ に任せる。一方向で、連絡先側の編集は上書きしない。前提は実験 0002 で確かめた |
| [0019](0019-detect-and-merge-duplicate-cards.md) | Accepted | 同じ人の名刺を、メール・携帯番号・氏名（旧字体を寄せる）の一致で見つけ、利用者の判断でまとめる。先に保存した名刺の `UID` を残し、所属は選んだ側、連絡先は両方、名刺の画像は両方を残す。自動ではまとめない |
| [0020](0020-distribute-signed-apk-on-github-releases.md) | Accepted | 署名した APK を GitHub Releases に置き、更新は Obtainium に任せる。`v*` のタグで CI がビルドし、承認の要る Environment の鍵で `apksigner` だけが署名する。版は `yosuga.version` の 1 か所で決める |
| [0021](0021-rename-to-yosuga.md) | Accepted | アプリの名前を yosuga に、パッケージ名を `com.yutakobayashi.yosuga` に、リポジトリを `yutakobayashidev/yosuga` にする。最初のリリースの前に、固定される識別子を揃える |
| [0022](0022-analyze-all-unprocessed-and-stop-on-repeating-failures.md) | Accepted | 未処理の画像を、枚数を確認したうえでまとめて解析の列に入れる。列は、次の画像でも同じ理由で失敗する場合（利用上限・認証など）に、残りを送らずに止まる。ADR 0015 の「失敗しても次へ進む」を置き換える |
| [0023](0023-keep-analyzing-in-the-background-with-workmanager.md) | Accepted | 解析の列を WorkManager に載せ、アプリを閉じても続け、起動時に残りを再開する。リクエストを送れなかった画像だけを自動で送り直し、送ったあとに応答を受け取れなかった画像と、途中でプロセスが終わった画像は送り直さない。ADR 0015 の「プロセスの中だけで動かす」を置き換える |
| [0024](0024-edit-saved-cards-and-keep-edits-across-reanalysis.md) | Accepted | 保存済みの名刺を編集でき、いつでも解析し直せる。手で直した項目を覚え、解析し直した結果を確認するときに、手で直した値を既定で残す。新しい読み取りと違う項目は、どちらを残すか選べる |
