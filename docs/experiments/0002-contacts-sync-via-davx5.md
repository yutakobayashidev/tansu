# 実験 0002: ほかのアプリが書いた連絡先を DAVx⁵ が CardDAV へ上げるか

- 状態: 実施済み（2026-12-04）。E1 と E6 の一部は、実装のときに確かめる
- 対応する決定: [ADR 0018](../adr/0018-sync-cards-to-contacts-for-carddav.md)

## 目的

ADR 0018 は、yosuga が DAVx⁵ のアドレス帳のアカウントに連絡先を書き、DAVx⁵ が CardDAV サーバーへ上げることを前提にしている。この前提は、2026-12-04 にソースと公式文書を読んで立てたもので、動かして確かめていない。実装の前に確かめる。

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
| E7 | サーバー側で vCard を書き換えると、端末の raw contact はどうなるか | `_ID` と `SYNC1` が残り、データ行が入れ替わる。yosuga が「編集された」と判定できる |
| E8 | DAVx⁵ の同期間隔が「手動」のとき、書き込みは自動で上がるか | 上がらないなら、設定画面でその旨を案内する |

## 手順

2026-12-04 に、開発用 AVD（API 36、google_apis、x86_64）で行った。

- DAVx⁵ 4.5.22-ose（F-Droid、versionCode 405220004）
- Radicale（nixpkgs、認証なし）。ホストの `0.0.0.0:5232` で動かし、AVD からは `http://10.0.2.2:5232/tester/` で接続した。アドレス帳は `MKCOL` で `/tester/contacts/` に作った
- DAVx⁵ は、ログインの Intent（`at.bitfire.davdroid/.ui.setup.LoginActivity`、`-d http://10.0.2.2:5232/tester/ --es username tester --es password x`）で設定し、アドレス帳の同期を有効にした。連絡先の権限は `pm grant` で与えた
- 連絡先への書き込みは `adb shell content insert/update/delete` で行った。呼び出し元はシェル（`com.android.shell`）で、DAVx⁵ とは別のアプリである。`CALLER_IS_SYNCADAPTER` は付けていない

```console
$ adb shell content insert --uri content://com.android.contacts/raw_contacts \
    --bind account_type:s:at.bitfire.davdroid.address_book \
    --bind account_name:s:'Experiment (tester) #1' \
    --bind sync1:s:11111111-2222-4333-8444-555555555555
$ adb shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:1 \
    --bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:'検証 花子' --bind data2:s:'花子' --bind data3:s:'検証'
（組織・電話 3 種・メール・メモ・ニックネーム・住所も同じように挿入）
```

## 結果

| # | 結果 | 観察 |
|---|---|---|
| E1 | 一部確認 | シェルからは、`content://com.android.contacts/settings` の問い合わせで `account_name=Experiment (tester) #1, account_type=at.bitfire.davdroid.address_book` が取れた。`dumpsys account` にも同じアカウントがある。ふつうのアプリ（`READ_CONTACTS` だけを持つ）から取れるかは、実装のときに確かめる |
| E2 | 合格 | 挿入の直後は `dirty=1, sourceid=NULL`。同期のあと、サーバーに `11111111-2222-4333-8444-555555555555.vcf` ができ、中身は `UID:11111111-2222-4333-8444-555555555555` だった。raw contact は `dirty=0, sourceid=<UUID>.vcf, sync2=<ETag>` になった |
| E3 | 合格 | 役職のデータ行を更新すると `dirty=1` になり、同期のあと、同じファイルの `TITLE` が変わった。ファイルは増えなかった |
| E4 | 合格 | raw contact を削除すると `deleted=1, dirty=1` になり、同期のあと、行もサーバーのファイルも無くなった |
| E5 | 合格 | E2・E3・E7 を通して、raw contact の `_id=1` と `sync1` は変わらなかった |
| E6 | 一部確認 | 下の vCard のとおり。ニックネームは `NICKNAME` として残る。ウェブサイトと写真は、`adb shell content` では挿入できなかったので（値に `:` を含められない）、実装のときに確かめる |
| E7 | 合格 | サーバーの vCard のメモと携帯番号を書き換えると、同期のあと、raw contact の `_id` と `sync1` はそのままで、データ行がすべて入れ直された（データ行の `_id` が 1〜9 から 10〜18 に変わり、`version` が 11 から 21 になった）。`dirty` は 0 のままである |
| E8 | 合格（既定の設定） | DAVx⁵ の画面を開かずに挿入すると、約 1 分後に自動でアップロードされた（`dumpsys content` に `LOCAL` の同期が記録された）。同期間隔を「手動」にした場合は確かめていない |

アップロードされた vCard（E2 の時点）:

```
BEGIN:VCARD
VERSION:3.0
PRODID:+//IDN bitfire.at//DAVx5/4.5.22-ose ez-vcard/0.12.2
UID:11111111-2222-4333-8444-555555555555
ADR;TYPE=work:;;〒100-0000 東京都千代田区架空町1-2-3;;;;
EMAIL;TYPE=work:hanako.kensho@example.com
FN:検証 花子
N:検証;花子;;;
NICKNAME:Hanako Kensho
NOTE:実験 0002
ORG:株式会社見本システムズ;開発部
REV:2026-12-04T13:17:41Z
TEL;TYPE=work:03-0000-0000
TEL;TYPE=cell:090-0000-0000
TEL;TYPE=fax,work:03-0000-0001
TITLE:主任
END:VCARD
```

データ行と vCard の対応（電話の `data2`: 3 = 勤務先、2 = 携帯、4 = 勤務先 FAX）:

- 住所は、整形済みの 1 行（`data1`）だけを入れると、`ADR` の番地の要素に入る
- Radicale が vCard 4 を広告しないので、DAVx⁵ は vCard 3.0 で上げた

## 分かったこと

- ADR 0018 の前提（ほかのアプリが書いた連絡先を DAVx⁵ が上げる、`SYNC1` が `UID` とファイル名になる、更新と削除が伝わる）は、DAVx⁵ 4.5.22 で成り立つ
- サーバーで編集されると、データ行がすべて入れ直される。yosuga は、データ行の `_id` ではなく内容で、編集されたかを判定する必要がある
- `fn_alt` はニックネームのデータ行に入れれば、`NICKNAME` として残る

## 実装での確認（2026-12-04、PR #110）

同じ環境で、yosuga の debug ビルドから通しで確かめた。

| 問い | 結果 |
|---|---|
| E1: ふつうのアプリからのアカウントの列挙 | 合格。`READ_CONTACTS` を与えた yosuga の設定画面に、`Experiment (tester) #1` が出た（`ContactsContract.Settings` の問い合わせ） |
| 名刺 4 件の書き込みとアップロード | 合格。raw contact の `SYNC1` が名刺の `UID` になり、約 1 分で `<UID>.vcf` が 4 つできた |
| E6: 写真 | 合格。候補が 1 件の名刺にだけ `PHOTO;ENCODING=b;TYPE=jpeg` が付いた |
| アップロードのあとの、編集の誤判定 | 起きない。もう一度同期しても「4 件を連絡先に書き込み済み」のままだった |
| サーバー側の編集の検出 | 合格。vCard に `NOTE` を足して DAVx⁵ を同期すると、「1 件は連絡先の側で編集されているため、上書きしていません」と出た |
| 書いた内容を同じ要約で読み戻せるか | 合格。`AndroidContactsAccessTest`（項目をすべて持つ名刺、`N` の無い名刺、役職だけ・部署だけの名刺）が AVD で通った |

## 残り

- E6: ウェブサイト（`URL`）が vCard にどう写るか。連絡先への読み書きは `AndroidContactsAccessTest` で確かめたが、DAVx⁵ を通した結果は見ていない
- 同期間隔が「手動」のとき、読み取り専用のアドレス帳に書いたとき
- 実機

DAVx⁵ の版を上げたら、E2〜E5 を確かめ直す。
