# E1–E3: Sign in with ChatGPT の疎通・画像入力・json_schema 可否

- Status: Done（2026-12-02 実施。E1・E2・E3 とも pass）
- Date: 2026-11-26
- 関連: ADR 0001（SIWC は機能フラグで隔離）
- 目的: SIWC のフラグを外せるかを、3つの実測で決める

## 前提

- Linux、`curl`、`jq`、`python3`、`openssl`
- ChatGPT Go / Plus / Pro / Business のいずれかの契約
- 作業ディレクトリは**リポジトリの外**: `/tmp/opencode/siwc-spike`
- テスト画像は自分で作ったダミー名刺。実在の知人の名刺は使わない（画像は OpenAI に送信される）
- アクセストークン、認可コード、発行された `client_id` を Git・ログ・Issue に貼らない

## 記録表

| 項目 | 値 |
|---|---|
| 実施日 / 実施者 | 2026-12-02 / yutakobayashidev |
| 契約プラン | ChatGPT Plus |
| E1 結果（response.completed まで到達） | 到達した（`gpt-6.2-sol`、応答テキスト `OK`） |
| 発行 client_id の prefix（`oaiapp_...` の有無） | `oaiapp_` あり |
| 付与スコープに `chatgpt.tokens.use.direct` があるか | ある。付与スコープは `chatgpt.tokens.use.direct email offline_access openid profile resource.invoke` |
| E2 で使えたモデル slug | `gpt-6.2-sol`、`gpt-6-luna`、`gpt-5.6-luna`（試した 3 つすべて） |
| E2 抽出できた FN（ダミー名刺と一致したか） | 3 つとも「検証 花子」を返し、一致した |
| E3 の `text.format` 可否 | 可。3 slug とも 200 で、スキーマに一致する JSON が返った |
| 各段の所要時間 | トークン交換は即時（`expires_in` 3600 秒、refresh token あり）。`/v1/models` 1.5 秒、E1 1.6 秒、E2 4.7–7.1 秒、E3 4.5–8.6 秒（いずれも 1 回の HTTP 応答完了まで） |

## E1: Responses API への疎通

### 1. PKCE・state・nonce・host ID を作る

```bash
mkdir -p /tmp/opencode/siwc-spike && cd /tmp/opencode/siwc-spike
python3 - <<'PY'
import base64, hashlib, os, secrets, uuid
v = base64.urlsafe_b64encode(os.urandom(48)).rstrip(b'=').decode()
c = base64.urlsafe_b64encode(hashlib.sha256(v.encode()).digest()).rstrip(b'=').decode()
state, nonce = secrets.token_urlsafe(24), secrets.token_urlsafe(24)
host = "urn:uuid:" + str(uuid.uuid4())
open("pkce.txt", "w").write(f"{v}\n{state}\n{nonce}\n{host}\n")
print("verifier :", v)
print("challenge:", c)
print("state    :", state)
print("nonce    :", nonce)
print("host     :", host)
PY
```

### 2. コールバックリスナを先に起動する

`redirect_uri` のパスは `/auth/callback` 固定、ホストは `127.0.0.1`、ポートのみ可変。`localhost` は不可。

```bash
python3 - <<'PY'
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import urlparse, parse_qs
class H(BaseHTTPRequestHandler):
    def do_GET(self):
        q = parse_qs(urlparse(self.path).query)
        with open("/tmp/opencode/siwc-spike/callback.txt", "w") as f:
            for k, v in q.items():
                f.write(f"{k}={v[0]}\n")
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.end_headers()
        self.wfile.write("<p>done. go back to the terminal.</p>".encode())
        self.server.shutdown()
    def log_message(self, *a):
        pass
HTTPServer(("127.0.0.1", 1455), H).serve_forever()
PY
```

### 3. 認可 URL を開く

各値を URL エンコードして組み立てる。

```
https://auth.openai.com/api/accounts/authorize
  ?client_id=dynamic_agent_client
  &agent_name_hint=yosuga
  &ext_agent_host_id=<host>
  &response_type=code
  &redirect_uri=http%3A%2F%2F127.0.0.1%3A1455%2Fauth%2Fcallback
  &scope=openid+profile+email+offline_access+resource.invoke+chatgpt.tokens.use.direct
  &resource=https%3A%2F%2Fapi.openai.com%2Fv1
  &state=<state>
  &nonce=<nonce>
  &code_challenge_method=S256
  &code_challenge=<challenge>
```

承認後、`callback.txt` に `code` と `state`、新規登録なら発行された `client_id`（`oaiapp_...`）が入る。`state` が一致することを確認する。

### 4. トークン交換

`client_id` には**発行された値**を使う。`dynamic_agent_client` を保存・使用してはいけない。

```bash
curl -sS https://auth.openai.com/api/accounts/oauth/token \
  -H 'Content-Type: application/x-www-form-urlencoded' \
  --data-urlencode grant_type=authorization_code \
  --data-urlencode client_id=<issued client_id> \
  --data-urlencode code=<code> \
  --data-urlencode code_verifier=<verifier> \
  --data-urlencode redirect_uri=http://127.0.0.1:1455/auth/callback \
  --data-urlencode resource=https://api.openai.com/v1 \
  -o token.json
jq '{token_type, expires_in, scope, has_access: (.access_token != null), has_refresh: (.refresh_token != null)}' token.json
```

### 5. モデル一覧

```bash
AT=$(jq -r .access_token token.json)
curl -sS https://api.openai.com/v1/models -H "Authorization: Bearer $AT" \
  | jq -r '.models[] | select(.visibility == "list") | .slug' | head -20
```

### 6. テキストだけで 1 回呼ぶ

```bash
curl -N -sS https://api.openai.com/v1/responses \
  -H "Authorization: Bearer $AT" -H 'Content-Type: application/json' \
  -d '{
    "model": "<slug>",
    "instructions": "Return the single word OK and nothing else.",
    "input": [{"role": "user", "content": [{"type": "input_text", "text": "OK?"}]}],
    "store": false,
    "stream": true
  }'
```

`response.completed` が来れば E1 通過。`temperature`、`max_output_tokens`、system ロールのメッセージは送らない。

## E2: 画像入力

ダミー名刺を長辺 1600px 程度の JPEG にして使う。

```bash
IMG=$(base64 -w0 card.jpg)
jq -n --arg img "data:image/jpeg;base64,$IMG" --arg m "<slug>" '{
  model: $m,
  instructions: "Extract every business card in the image as JSON. Do not guess values that are not printed.",
  input: [{role: "user", content: [
    {type: "input_text", text: "List the cards."},
    {type: "input_image", image_url: $img}
  ]}],
  store: false,
  stream: true
}' > req.json
curl -N -sS https://api.openai.com/v1/responses \
  -H "Authorization: Bearer $AT" -H 'Content-Type: application/json' --data @req.json
```

判定: ダミー名刺の `FN` が正しく返る。400 ならエラーコードと `param` を記録し、別の `slug` で再試行する。

## E3: json_schema

E2 のボディに `text` を足す。strict モードでは全プロパティが `required`、`additionalProperties: false`。無い値は空文字で返させる。

```json
"text": {
  "format": {
    "type": "json_schema",
    "name": "cards",
    "strict": true,
    "schema": {
      "type": "object",
      "additionalProperties": false,
      "required": ["cards"],
      "properties": {
        "cards": {
          "type": "array",
          "items": {
            "type": "object",
            "additionalProperties": false,
            "required": ["fn", "family", "given", "org", "title", "tel", "email", "adr", "url", "note", "uncertain_fields"],
            "properties": {
              "fn": {"type": "string"},
              "family": {"type": "string"},
              "given": {"type": "string"},
              "org": {"type": "string"},
              "title": {"type": "string"},
              "tel": {"type": "array", "items": {"type": "string"}},
              "email": {"type": "array", "items": {"type": "string"}},
              "adr": {"type": "string"},
              "url": {"type": "string"},
              "note": {"type": "string"},
              "uncertain_fields": {"type": "array", "items": {"type": "string"}}
            }
          }
        }
      }
    }
  }
}
```

判定: 200 かつスキーマ一致の JSON。400 なら設定値 `structured_output = off`（プロンプト指示 + パース）を既定にする。

## 判定と分岐

| E1 | E2 | E3 | 決定 |
|---|---|---|---|
| pass | pass | pass | フラグ解除可。既定モデル = E2 で通った slug。`structured_output = auto` |
| pass | pass | fail | フラグ解除可。`structured_output = off` を既定に |
| pass | fail | — | SIWC はこの用途に使えない。BYO のみで出荷し、SIWC は保留 |
| fail | — | — | 参加資格・プラン・環境の問題。エラーコードで切り分ける |

## 結果

判定表の 1 行目（E1・E2・E3 とも pass）に当たる。SIWC のフラグは解除できる。既定モデルは `gpt-6.2-sol`、`structured_output` の既定は `auto` とする。

### E1

ChatGPT Plus のアカウントで認可した。コールバックには `code`・`state`・`iss`・`scope` と発行された `client_id`（`oaiapp_...`）が返り、`state` は送った値と一致した。トークン交換は 200 で、`/v1/models` も 200 だった。テキストだけの呼び出しは `response.created` から `response.completed` まで届き、`OK` を返した。

承認は Linux 側で生成した認可 URL を Android 端末（Galaxy）のブラウザで開いて行った。`redirect_uri` は `127.0.0.1` 固定なので、リダイレクトは端末自身に向かって接続に失敗する。アドレスバーに残った URL から `code` を取り出し、Linux 側でトークン交換した。Android のブラウザで認可画面と承認が通ることは確認できたが、端末内のループバックで受ける構成（E4）は未検証のまま残る。

### `/v1/models` の形

応答は OpenAI 公開 API の `{"data": [...]}` ではなく、`{"models": [...]}` だった。各要素は `slug`・`visibility`・`input_modalities` などを持つ。`visibility == "list"` のモデルは 10 個あり、すべて `input_modalities` に `image` を含んでいた。BYO の接続確認は `/models` の応答コードだけを見ている。SIWC でモデル一覧から選ばせる場合は、この形を SIWC モジュールで読む。

### E2

試した 3 slug はいずれも 200 で `response.completed` まで届いた。出力のキー名はモデルごとに異なった（`name` / `name.ja` など）が、どれも「検証 花子」と会社名・電話・メール・住所・URL を印字どおりに返した。

### E3

E2 のリクエストに手順書のスキーマを `text.format`（`strict: true`）で足した。3 slug とも 200 で、`cards` の各要素が 11 個のキーをすべて持ち、配列の項目は配列で返った。`unsupported_parameter` などの 400 は出なかった。

`fn` の値はモデルで分かれた。`gpt-6.2-sol` は「検証 花子」を返したが、`gpt-6-luna` と `gpt-5.6-luna` は「Hanako Kensho」を返した。名刺に漢字表記とローマ字表記が併記されているとき、どちらを `fn` にするかを指示文で決めておく必要がある。

### 実装への影響

- SIWC の接続先は Responses API（`POST /v1/responses`）である。現在の解析クライアントは Chat Completions（`/chat/completions`）を呼ぶため、SIWC では要求本文の組み立てと SSE の読み取りを別に用意する。
- `temperature`・`max_output_tokens`・system ロールは今回も送っていない。これらを送った場合の挙動は確かめていない。
- 機能フラグの実装方式は [ADR 0006](../adr/0006-siwc-feature-flag-via-gradle-property.md) で決めた。

## E6: 1 回の解析で使う量（#42）

2026-12-02〜03 に送った要求の `response.completed` に含まれる `usage` を集計した。画像は長辺 1600px・約 60KB の架空の名刺 1 枚で、どれも 1 回の HTTP 要求である。

| 要求 | モデル | 入力トークン（うち画像） | 出力トークン（うち推論） | 合計 |
|---|---|---|---|---|
| E2（`text.format` なし） | `gpt-6.2-sol` | 1,834（1,802） | 139（0） | 1,973 |
| E2 | `gpt-6-luna` | 1,834（1,802） | 263（112） | 2,097 |
| E2 | `gpt-5.6-luna` | 1,834（1,802） | 242（106） | 2,076 |
| E3（`text.format` strict） | `gpt-6.2-sol` | 2,014（1,802） | 155（0） | 2,169 |
| E3 | `gpt-6-luna` | 1,972（1,802） | 223（108） | 2,195 |
| E3 | `gpt-5.6-luna` | 1,972（1,802） | 338（223） | 2,310 |
| 本番と同じ要求本文（PR #52 のゴールデン） | `gpt-6.2-sol` | 2,145（1,806） | 281（132） | 2,426 |

- 1 回の解析はおよそ 2,000〜2,500 トークンで、入力の 8 割以上が画像である。名刺の枚数が増えると出力が、画像が大きいと入力が増える。yosuga は長辺 2048px まで縮小せずに送るので（`AnalysisDefaults`）、1600px より大きい画像では入力がこれより増える
- プランの利用枠の何 % に当たるかは測れない。アプリから利用量を読む公式の手段が無い（openai/codex#54219）。ChatGPT の Settings → Usage の表示（週あたりの割合）で 1 回分の差を読み取れるかは確かめていない。利用者には、ChatGPT の使用量の設定で確認するよう案内する（#63 の「使用量を管理」）
- 同意画面と上限時の案内の文言は、この結果を受けて変える必要はない。具体的な回数や割合は書かず、「利用枠はほかのアプリと共有」「使用量は ChatGPT の設定で確認・制限できる」とだけ書く（ADR 0009）

## 失敗時の切り分け

公式の [Errors and recovery](https://developers.openai.com/siwc/token-sharing-open-source/errors-and-recovery.md) と [Models and inference §3](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference.md) に合わせた（2026-12-03 照合）。エラーコードがあればコードで、無ければ HTTP 状態で切り分ける。ストリームの途中で届く `response.failed` のエラーコードも同じ表で読む。どの行でも自動では送り直さない。

| 症状 | 意味 | 対処 |
|---|---|---|
| 429 `subscription_sharing_usage_limit_exceeded` | プランの利用上限、またはアプリごとの上限に達した | プランを使う要求を止め、[ChatGPT の使用量の設定](https://chatgpt.com/settings/usage)で確かめる。プラン全体が空とは限らず、リセット時刻はこのコードからは分からない |
| 503 `subscription_sharing_usage_unavailable` | 利用状況を確認できなかった | 資格情報を残し、時間を置いて再試行する。プラン未有効の意味ではない |
| 503 `subscription_sharing_user_unavailable` | ユーザー・ワークスペースの情報を一時的に確認できなかった | 同上 |
| コードの無い 503（`{"detail":"..."}` など） | 直接の経路が使えないか、有効になっていない | 同上。`detail` の文は診断用で、分類には使わない |
| 403 `subscription_sharing_user_not_eligible` | このユーザー・ワークスペース・ポリシーではプランを使えない | 制限を説明する。同じ要求やサインインを繰り返さない。API キー（BYO）に切り替えられる |
| 403 `chatpass_v2_scope_not_authorized`・`chatpass_v2_invalid_authorization_context` | 署名された権限の文脈が操作を許していない | クライアントと付与の設定を確かめる。再試行や支払い方法の変更では直らない |
| 403 `subscription_sharing_route_not_supported` | メソッドかエンドポイントが対象外 | `POST /v1/responses` を使っているかを確かめる |
| コードの無い 403 | 提供地域などのポリシーで受け付けられなかった | 制限を示す。再サインインでは直らない |
| 401、401 `subscription_sharing_invalid_user` | 署名された身元か権限が受け付けられなかった | 要求 ID を残し、資格情報の失敗として調べる。トークンを捨ててサインインし直す |
| 更新で `invalid_grant`・`invalid_refresh_token`・`refresh_token_expired` など | refresh token が使えない | トークンを捨て、保存済みの client_id で認可からやり直す |
| 400 `subscription_sharing_unsupported_capability` | 入力・ツール・モデルなどを受け付けなかった | `error.param` を見て該当の項目を外す。同じ本文を送り直さない |
| 400 `unsupported_parameter` | 送ってはいけない項目 | `temperature`・`max_output_tokens`・system を除去 |
| 交換で `invalid_grant` | code / verifier / redirect_uri の不一致 | 新しい認可からやり直す |
| 認可のコールバックが `access_denied`、または付与スコープに `chatgpt.tokens.use.direct` が無い | 利用者がプランの利用を許可しなかった | サインインを失敗にせず、プランを使わない状態にする。API キーを使うか、保存済みの client_id と `prompt=consent` でもう一度許可を求めるかを選ばせる |

## 後始末

- `/tmp/opencode/siwc-spike` を削除する。`token.json` を残さない。
- Issue には結果（可否・エラーコード・slug）だけを書き、トークンと認可コードを書かない。

## 見積

E1 30分 / E2 20分 / E3 20分。E4（Android のループバック実機）は本手順の対象外で、別途半日。
