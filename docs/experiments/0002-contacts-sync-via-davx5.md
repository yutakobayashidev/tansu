# 実験 0002: ほかのアプリが書いた連絡先を DAVx⁵ が CardDAV へ上げるか

- 状態: 未実施
- 対応する決定: [ADR 0018](../adr/0018-sync-cards-to-contacts-for-carddav.md)

## 目的

ADR 0018 は、tansu が DAVx⁵ のアドレス帳のアカウントに連絡先を書き、DAVx⁵ が CardDAV サーバーへ上げることを前提にしている。この前提は、2026-12-04 にソースと公式文書を読んで立てたもので、動かして確かめていない。実装の前に確かめる。

## 環境

- 開発用 AVD（API 36、google_apis）。`docs/testing.md` の手順で起動する
- DAVx⁵: F-Droid の APK。版を記録する
- CardDAV サーバー: ホストで動かす Radicale。AVD からは `http://10.0.2.2:<port>/` で届く
- 連絡先への書き込みは、`adb shell content insert` か、確認用の小さなアプリで行う

## 確かめること

| # | 問い | 合格の条件 |
|---|---|---|
| E1 | `READ_CONTACTS` を持つアプリから、DAVx⁵ のアドレス帳のアカウント（種別 `at.bitfire.davdroid.address_book`）を列挙できるか | `AccountManager.getAccountsByType` か、`ContactsContract.Settings` の問い合わせで、アカウント名が取れる |
| E2 | ほかのアプリが、そのアカウントに `SYNC1=<UUID>` 付きで挿入した raw contact を、DAVx⁵ がアップロードするか | サーバーに `<UUID>.vcf` ができ、中の `UID` が同じ UUID である |
| E3 | 挿入した raw contact のデータ行を更新すると、サーバーの vCard が更新されるか | 同じファイルの内容が変わる。別のファイルは増えない |
| E4 | raw contact を削除すると、サーバーから消えるか | `<UUID>.vcf` が無くなる |
| E5 | 同期のあと、raw contact の `_ID` と `SYNC1` は残るか | `SYNC1` で同じ行を見つけられる |
| E6 | 各データ行が、vCard のどのプロパティになるか。`fn_alt`（別表記の氏名）と SNS は、どの行に入れると残るか | 氏名・組織・部署・役職・電話 3 種・メール・住所・URL・メモ・写真が、期待したプロパティで出る。`fn_alt` と SNS の入れ先が決まる |
| E7 | サーバー側で vCard を書き換えると、端末の raw contact はどうなるか | `_ID` と `SYNC1` が残り、データ行が入れ替わる。tansu が「編集された」と判定できる |
| E8 | DAVx⁵ の同期間隔が「手動」のとき、書き込みは自動で上がるか | 上がらないなら、設定画面でその旨を案内する |

## 手順

（実施するときに、打ったコマンドと出力をそのまま記録する）

## 結果

（未実施）
