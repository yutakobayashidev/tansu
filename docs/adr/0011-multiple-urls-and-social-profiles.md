# ADR 0011: URL を複数持ち、SNS のアカウントを分け、ハンドルの URL は書き出すときに組み立てる

## Status

- Accepted

## Decision Drivers

- 名刺には、会社のサイトと個人の SNS など、複数の URL やアカウントが並ぶことが多い。これまでは URL を 1 つしか持てず、ほかは捨てるか `NOTE` に入っていた
- SNS は URL ではなく「ロゴ + `@taro`」の形で印字されることが多い
- 印字されていない値を推測で補わず、印字された値を整形しない（承認済み計画 #3）
- 別人のアカウントにつながるリンクを作ってはいけない

## Context

RFC 9554（2024）は、SNS のプロフィールを表す `SOCIALPROFILE` プロパティと `SERVICE-TYPE` パラメータを vCard に加えた（3.5、4.9）。値は URI が既定で、TEXT（ハンドル）にする場合は `SERVICE-TYPE` が必須である。

一方で、Google の連絡先は `URL` の行しかリンクとして取り込まず、`X-SOCIALPROFILE` は Apple の連絡先だけが読む、という報告がある。ハンドルのままでは、Android で実質使えない。

## Options Considered

- SNS を `URL` か `NOTE` に入れる: 実装は簡単だが、サービス名とハンドルの区別が失われる
- `SOCIALPROFILE` だけを出す: 標準どおりだが、多くの連絡先アプリでリンクにならない
- ハンドルから URL を LLM に組み立てさせて保存する: 推測が値に混ざり、URL の形が変わったとき（twitter.com → x.com など）に直せない
- 保存は印字どおりにし、書き出すときにアプリのコードが決まった規則で URL を組み立てる

## Decision

- 解析のスキーマの `url` を文字列の配列にする。ウェブサイトの URL を印字どおりにすべて入れる
- `social` を加える。要素は `service`（サービス名。名前かロゴが印字されていなければ `null`）と `value`（印字されたハンドルか URL）で、SNS のプロフィール URL は `url` ではなくこちらに入れる
- 保存するのは印字どおりの値だけで、組み立てた URL は保存しない
- 書き出すときに、次の規則で URL を組み立てる（`SocialProfileLinks`）
  - サービス名があり、規則を用意したサービス（X・Twitter・Instagram・GitHub・Threads・YouTube・TikTok・Bluesky・Facebook）なら、そのサービスのプロフィール URL にする。ハンドルは先頭の `@` を除き、英数字と `.`・`_`・`-` だけのときに限る
  - `@user@host` の形は、サービス名が無くても `https://host/@user` にする（Mastodon などの分散型 SNS。URL がホストから一意に決まる）
  - LinkedIn は、個人（`/in/`）と会社（`/company/`）を区別できないので組み立てない
  - それ以外（サービスが分からない・規則が無い・形が合わない）は組み立てない
- vCard では次のように出す
  - ウェブサイト: `URL` を 1 行ずつ
  - 値が URL の SNS: `SOCIALPROFILE[;SERVICE-TYPE=…]:<URL>` と `URL:<URL>`
  - サービス名のあるハンドル: `SOCIALPROFILE;SERVICE-TYPE=…;VALUE=text:<ハンドル>` と、組み立てられれば `URL:<組み立てた URL>`
  - サービス名の無いハンドル: TEXT 値にはサービス名が必須なので、`@user@host` なら組み立てた URL で出し、それ以外は `NOTE` に印字どおり残す
- CSV では `url` 列を複数値（`;` 区切り）にし、`url` の後に `social` 列を加える。各要素は、サービス名があれば `サービス名=値`、無ければ値だけにする
- 保存データ（Room）を版 6 にし、`urls`・`social` 列を足す。以前の `url` 列は読むだけにし、版 6 より前の名刺はその URL を 1 件目として読む
- レビュー画面と画像詳細では、URL を 1 行ずつ、SNS を「SNS」の行（`サービス名: 値`）として出す

## Consequences

- Positive: 複数の URL と SNS を失わずに持てる
- Positive: ハンドルだけの SNS も、主要なサービスなら連絡先アプリでリンクになる
- Positive: URL の形が変わっても、規則を直せば過去の名刺の書き出しにも反映される
- Negative: `URL` と `SOCIALPROFILE` の両方を読む連絡先アプリでは、同じリンクが 2 つ見えることがある
- Negative: 規則の無いサービスのハンドルはリンクにならない
- Negative: CSV のヘッダが変わり、ADR 0010 のヘッダを置き換える

## Adoption and Exceptions

- 本 ADR は ADR 0010 の CSV ヘッダを置き換える。CSV のヘッダは `uid,fn,fn_alt,n,org,org_unit,title,tel,tel_cell,fax,email,adr,url,social,note,photo_sha256` とする
- 規則を足すのは、ハンドルから URL が一意に決まるサービスに限る。サービスの URL の形が変わったら、`SocialProfileLinks` の規則を直す
- サービス名は、印字された名前かロゴからだけ決め、ハンドルの形から推測しない（`@user@host` は URL がホストから決まるので例外とする）

## 参考

- RFC 9554（vCard Format Extensions for JSContact）3.5 SOCIALPROFILE、4.9 SERVICE-TYPE
- RFC 6868（Parameter Value Encoding in iCalendar and vCard）3: `SERVICE-TYPE` の値の `^`・`"`・改行は `^^`・`^'`・`^n` に符号化する
- プロフィール URL の形は 2026-12-04 に各サービスで確かめた（Threads は `threads.net` から `threads.com` へ転送される）
