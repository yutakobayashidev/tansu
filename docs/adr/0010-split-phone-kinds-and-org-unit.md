# ADR 0010: 電話番号を携帯・FAX・その他に分け、部署を組織の単位として持つ

## Status

- Accepted

## Decision Drivers

- 名刺の多くは、会社の電話・携帯・FAX を「TEL」「携帯」「FAX」などの表示付きで並べている
- これまでは表示を捨てて `TEL` に並べていたため、連絡先アプリで携帯と FAX の区別がつかず、FAX に発信する恐れがあった
- 部署と役職を `TITLE` にまとめていたため、部署で整理できなかった
- 印字されていない値を推測で補わず、印字された値を整形しない（承認済み計画 #3）
- 出力は vCard 4.0（RFC 6350）に従う（ADR 0004）

## Context

RFC 6350 は、`TEL` の `TYPE` パラメータに `voice`・`fax`・`cell` などを定め（6.4.1）、`work`・`home` も使えるとしている（5.6）。`ORG` は「組織名;単位名;…」の構造化された値で、単位（部署）を持てる（6.6.4）。

## Options Considered

- 電話番号を `{number, type}` の配列にする: 種類を自由に増やせるが、解析のスキーマ・保存・既存のテストがすべて形を変える
- 種類ごとに配列を分ける（`tel`・`tel_cell`・`fax`）: 種類は 3 つに固定されるが、既存の `tel` の形を保ったまま足せる
- 部署を `TITLE` に残す: 変更は無いが、vCard の `ORG` の構造を使えない

## Decision

- 解析のスキーマに `org_unit`（部署）、`tel_cell`（携帯）、`fax`（FAX）を加える。`tel` は、携帯・FAX と示されていない電話番号とする
- 種類は、番号の横に印字された表示（Mobile・Cell・M・携帯、FAX・F など）だけで決める。表示の無い番号は `tel` に入れる。番号は表示を除いて印字どおりに写す
- `title` は役職だけとし、部署が別に印字されていれば `org_unit` に入れる
- vCard では次のように出す
  - `ORG:<org>;<org_unit>`（部署が無ければ `ORG:<org>`）
  - `tel` → `TEL;TYPE=work,voice:`、`tel_cell` → `TEL;TYPE=cell:`、`fax` → `TEL;TYPE=work,fax:`。名刺の番号は仕事用なので、携帯以外に `work` を付ける
- CSV のヘッダを `uid,fn,fn_alt,n,org,org_unit,title,tel,tel_cell,fax,email,adr,url,note,photo_sha256` にする。複数の値は `;` で区切る（ADR 0004）
- 保存データ（Room）を版 5 にし、`org_unit`・`tel_cell`・`fax` の列を足す。既存の名刺は、部署が無く、すべての番号が `tel` にあるものとして読む。後から分け直す手段は作らない（成功後の再解析はスコープ外）
- レビュー画面と画像詳細では、値があるときだけ「部署」「携帯」「FAX」の行を出す

## Consequences

- Positive: 連絡先アプリで、携帯・勤務先・FAX が区別されて取り込まれる
- Positive: 部署が `ORG` の単位として入り、会社・部署で整理できる
- Negative: CSV のヘッダが変わり、ADR 0008 の固定ヘッダを置き換える。以前の CSV を読む外部の仕組みがあれば列位置がずれる
- Negative: 表示の無い携帯番号（090 などで始まるだけのもの）は、推測しないので `tel` に入る
- Negative: 種類はこの 3 つに固定される。ポケベルやビデオ通話などの番号は `tel` に入る

## Adoption and Exceptions

- 本 ADR は ADR 0008 の CSV ヘッダを置き換える。ADR 0008 のほかの決定は有効である
- 番号の形（市外局番など）から種類を推測しない
- `TEL` の値は印字どおりの TEXT で出し、`tel:` の URI にはしない。RFC 6350 6.4.1 は URI にすることを SHOULD とするが、`tel:` の URI（RFC 3966）には国番号か `phone-context` が要り、印字からは決められない。国番号を推測で補わない
