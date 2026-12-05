# ADR 0009: SIWC を既定で有効にする

## Status

- Accepted

## Decision Drivers

- ADR 0001 は、SIWC を既定にする前に「提供条件とモバイル対応を確認した新しい ADR」でフラグの扱いを決めることを求めている
- ChatGPT の有料プランを契約している利用者に、API キーを用意させたくない（ADR 0001）
- SIWC の仕様はプレビュー扱いで、OpenAI の都合で変わりうる
- 既定を変える変更では、`gradle.properties` の既定値と同意画面の文言を同時に更新する（ADR 0001・0006 の Adoption）

## Context

Epic #48 で SIWC を実装したあと、公式ドキュメント（2026-12-03 に照合）とのずれが見つかり、Epic #65 で直した。直したのは、発行済みの `client_id` と端末の識別子の再利用（#60）、サインアウトでの revoke（#61）、ID トークンの検証（#59）、エラーの分類（#62）、UI/UX ガイドライン（#63）である。実機（Galaxy S23 FE）では、初回サインイン・プランの利用を断ったあとの許可し直し・再起動後の状態・モデル一覧・サインアウトと再サインインを確かめた（#56）。

### 提供条件

- 公式の開発者向けドキュメントは、プランの利用を「すべてのオープンソースのパートナー」と、選ばれた非公開のクライアントに提供している。このドキュメントは、オープンソースで手元で動かすアプリを対象とし、有料のアプリやサーバー上で動かすアプリには申し込みフォームを求めている
- yosuga は Apache-2.0 のオープンソースで、端末の中で動き、無料である。したがって対象に入る
- 使えるプラン: 利用者向けの公式ページ（ChatGPT の Learn とヘルプセンター、2026-12-04 に照合）は、どちらも Go・Plus・Pro・Business とする。開発者向けドキュメントの「Plus と Pro」は範囲を狭く書いた記述である。使えるかどうかは OpenAI が要求ごとに判定し、使えないアカウントでは `subscription_sharing_user_not_eligible` が返る。yosuga はこれを「このアカウントでは使えない」として API キーへの切り替えを案内する（#62）。したがって、どのプランで使えるかによってアプリの動作は変わらない。実測は Plus で行った
- Plus の 5 時間あたりの上限は、プランを使うすべてのアプリで共有される。アプリから残量を読む公式の手段は無い（openai/codex#54219）

### モバイル対応

- 公式は、`127.0.0.1` のループバックで認可コードを受け、システムのブラウザで認可画面を開く流れを定めている。Android では Custom Tabs で開き、端末内の `127.0.0.1` で受けて、承認後にアプリへ戻れることを実機で確かめた
- 公式の「Preview limitations」は Responses API への制限を列挙している。yosuga が使う形（`store: false`・`stream: true`・`instructions`・画像入力・`text.format` の strict）はその範囲に収まる
- 承認中にアプリのプロセスが終了した場合: 開き直すと ChatGPT の画面が前に残る。閉じると yosuga に戻り、サインインをやり直せる。保存済みの状態は壊れない（実機で確認）
- 初回の案内（「ChatGPT のプランを使っています」）: プランの利用を許可したサインインの直後に出ることを実機で確認した

## Options Considered

- 既定は無効のまま、SIWC は自分用のビルドでだけ使う: 仕様変更の影響を受けないが、プラン契約者が API キーを用意する負担が残り、ADR 0001 の目的を果たさない
- 既定で有効にし、フラグは残す: プラン契約者がそのまま使える。仕様が変わって使えなくなった場合は、`-Pyosuga.siwc=false` で BYO だけのビルドに戻せる
- 既定で有効にし、フラグを廃止する: 構成は単純になるが、仕様変更のときに SIWC を外す手段を失う

## Decision

- `gradle.properties` の `yosuga.siwc` を `true` にし、SIWC を既定で有効にする
- フラグとモジュールの分離（ADR 0006）は残す。CI はこれまでどおり有効・無効の両方をビルドする
- 認証方式の既定は API キー（BYO）のままとし、利用者が設定で「ChatGPT でサインイン」を選んだときだけ SIWC を使う
- サインインのボタンは ChatGPT のロゴを付けず、文字だけの「Continue with ChatGPT」とする。OpenAI の商標を使わないため（2026-12-04 に決定）
- 同意画面の文言を、この変更と同時に更新する。受け取る情報（基本情報だけで、ChatGPT の会話は受け取らない）、利用枠がほかのアプリと共有であること、使用量を ChatGPT の設定で管理できることを足す

## Consequences

- Positive: ChatGPT のプランを契約している利用者は、API キーを用意せずに解析できる
- Positive: 仕様が変わって使えなくなっても、`-Pyosuga.siwc=false` で SIWC を含まないビルドを作れる
- Negative: OpenAI の仕様変更が、既定のビルドに直接影響する。対策として、公式ドキュメント（開発者向けの全文と、利用者向けの Learn）の変化を週 1 回機械的に確かめ、変わっていれば差分を見て影響を判断する。使えなくなった場合は `-Pyosuga.siwc=false` のビルドに切り替える
- Negative: 残量を読む公式の手段が無い（openai/codex#54219）。公式の UI/UX ガイドラインもこの前提で、上限に達したときは ChatGPT の使用量の設定へ案内することを求めている。yosuga はそのとおりにしている（#63）
- Follow-up: 有料で配布する、またはサーバー上で動かす構成にする場合は、OpenAI の申し込みフォームを出し、この ADR を見直す

## Adoption and Exceptions

- 本 ADR は ADR 0001 の Follow-up（SIWC を既定にする場合の新しい ADR）に当たる。ADR 0006 の仕組みは変えず、既定値だけを変える
- SIWC を外したビルドを配布する場合は、`-Pyosuga.siwc=false` でビルドし、同意画面と SIWC の文言が含まれないことを確かめる

## 参考

- https://developers.openai.com/siwc/llms-full.txt （Sign in with ChatGPT の全ドキュメント、2026-12-03 に照合）
- https://help.openai.com/en/articles/20001542-using-your-chatgpt-plan-in-other-apps-and-sites
- 実験記録: [docs/experiments/0001-siwc-reachability.md](../experiments/0001-siwc-reachability.md)
