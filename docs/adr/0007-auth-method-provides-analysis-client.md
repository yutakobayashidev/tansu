# ADR 0007: 認証方式ごとに解析クライアントを提供し、SIWC は Responses API を使う

## Status

- Accepted

## Decision Drivers

- ADR 0001 は、解析側が SIWC と BYO を区別しないことを求めている
- SIWC で使えるのは Responses API（`POST /v1/responses`）だけである（[実験記録](../experiments/0001-siwc-reachability.md)）
- BYO は OpenAI 互換 API を受け入れる。互換 API の多くは Chat Completions だけを実装している
- ADR 0006 により、フラグが無効なビルドには SIWC のコードが入らない

## Context

現在の `AnalysisClient.analyze` は、BYO の形をした資格情報（base URL・モデル・API キー）を受け取り、Chat Completions を呼ぶ。SIWC は資格情報の形（アクセストークンと更新）も、要求本文の形（`input`・`instructions`・`text.format`）も、応答の読み方（SSE のイベント）も異なる。

ADR 0001 の「資格情報と接続先を返す一つのインターフェース」のままでは、解析クライアントが資格情報の種類を見てプロトコルを切り替えることになり、解析側に SIWC の分岐が入る。

## Options Considered

- BYO も Responses API に統一する: 経路は 1 本になるが、Responses API を実装していない互換 API（ローカル LLM など）が使えなくなる
- 資格情報にプロトコルの種別を持たせ、解析クライアントが切り替える: BYO でも Responses API を選べるが、解析クライアントの中に SIWC 固有の要求・応答処理が入る。フラグが無効なビルドにもそのコードが残る
- 認証方式ごとに、資格情報を束ねた解析クライアントを提供する: BYO は既存の Chat Completions クライアントを、SIWC モジュールは Responses API のクライアントを提供する。解析側は「いま選ばれている認証方式の解析クライアント」だけを受け取る

## Decision

- ADR 0001 の認証インターフェースを、「資格情報と接続先を返す」から「資格情報を束ねた解析クライアントを返す」に変える。設定が未完了なら何も返さない
- 解析を実行する側（`AnalysisRunner` と UI）は、返された解析クライアントの `analyze(image)` だけを呼ぶ。資格情報の型もプロトコルも参照しない
- BYO の解析クライアントは既存の Chat Completions 実装を使う
- SIWC の解析クライアントは SIWC モジュールに置き、Responses API を `store: false`・`stream: true` で呼ぶ。`temperature`・`max_output_tokens`・system ロールのメッセージは送らず、指示文は `instructions` に入れる。構造化出力は `text.format` の `json_schema`（strict）を使う
- 解析結果の型と失敗の分類は両方の解析クライアントで共通にする。SIWC 固有のエラー（プラン未有効、利用上限）も共通の分類のどれかに写す。利用上限を独立した分類にするかは、AC25 を実装する Issue で決める

## Consequences

- Positive: 解析側に SIWC の分岐が入らず、フラグが無効なビルドに Responses API のコードが残らない
- Positive: BYO の互換性（Chat Completions だけの API）を保てる
- Negative: スキーマと指示文が二つのプロトコルの要求本文に分かれて現れる。同じ内容を保つため、スキーマと指示文の定義は共通の場所に一つだけ置き、各クライアントはそれを要求本文に詰めるだけにする
- Negative: 既存の `AnalysisClient` と `AnalysisCredentialsProvider` の形が変わり、`AnalysisRunner` とテストの差し替えが要る

## Adoption and Exceptions

- 解析側のコードから `AnalysisCredentials` や SIWC のトークンを参照しない
- 新しいプロトコルや認証方式は、解析クライアントの実装として追加する
- 利用上限・一時的に使えない・このアカウントでは使えない・制限で使えない・再サインインが必要は、それぞれ独立した失敗の分類にする（AC25、#45、#62）。UI は分類だけを見て文言を選ぶので、表示を分けるには分類を分ける必要がある。分類の名前は認証方式に依存させず、BYO の解析クライアントはこれらを返さない。SIWC のエラーコードとの対応は [実験記録 0001](../experiments/0001-siwc-reachability.md) の「失敗時の切り分け」に置く
- 本 ADR は ADR 0001 の Decision の 1 項目目（認証インターフェースの形）を置き換える。ほかの項目は ADR 0001 のまま有効である
