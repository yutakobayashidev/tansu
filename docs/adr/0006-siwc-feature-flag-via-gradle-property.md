# ADR 0006: SIWC の機能フラグは Gradle property でモジュールの組み込みを切り替える

## Status

- Accepted

## Decision Drivers

- ADR 0001 は、フラグが無効なビルドで SIWC の画面・通信・依存を利用者に見せないことを求めている
- ADR 0001 は、SIWC の実装を別モジュールに置くことを求めている
- `app` は `buildConfig = false` であり、解析の既定値（`AnalysisDefaults`）もそれを前提に置いている
- release ビルドは `isMinifyEnabled = false` なので、未使用のコードと依存は R8 で取り除かれない

## Context

E1–E3（[実験記録](../experiments/0001-siwc-reachability.md)）はすべて pass し、SIWC のフラグを外せることが分かった。フラグを使う実装はまだない。実装に入る前に、フラグの値をビルドへどう渡すかを決める必要がある。

候補は二つあった。一つは `buildConfig = false` のまま Gradle property から渡す方式、もう一つは `buildConfig = true` に戻して `BuildConfig` の定数で分岐する方式である。

## Options Considered

- `buildConfig = true` に戻し、`BuildConfig.SIWC_ENABLED` で実行時に分岐する: 実装は単純である。しかし定数が `false` でも SIWC モジュールは依存に含まれ、minify が無効なので、そのコードと依存ライブラリが APK に残る。ADR 0001 の「依存を見せない」を満たさない。`AnalysisDefaults` の前提も変わる
- `buildConfig = false` のまま Gradle property（`yosuga.siwc`）で、SIWC モジュールを `app` の依存に含めるかを切り替える: フラグが無効なビルドには SIWC のコードも依存も入らない。代わりに、有効・無効の両方をビルドして確かめる手順が要る

## Decision

- `buildConfig = false` を維持する
- SIWC は独立した Gradle モジュールに置き、`app` は Gradle property `yosuga.siwc=true` のときだけそのモジュールに依存する。既定は無効とする
- `app` は SIWC の型を直接参照しない。SIWC モジュールは ADR 0001 の認証インターフェースの実装を提供し、`app` は依存に含まれたときだけそれを登録する。登録の差は、property に応じて切り替える source set の小さな配線コードに閉じ込める
- フラグを既定で有効にする変更は、`gradle.properties` の既定値と同意画面の文言を同じ変更で更新する（ADR 0001 の Adoption に従う）

## Consequences

- Positive: フラグが無効な APK には SIWC の画面・通信コード・依存ライブラリが含まれない
- Positive: `AnalysisDefaults` など `buildConfig = false` を前提にした既存コードを変えずに済む
- Negative: CI でフラグ有効・無効の両方をビルドしないと、無効側で壊れても気付けない
- Negative: 配線コードが source set ごとに二つになる
- Follow-up: SIWC モジュールを追加する変更で、両方のビルドを CI に加える

## Adoption and Exceptions

- `BuildConfig` は SIWC のフラグのために有効化しない。別の理由で有効化する場合も、SIWC のフラグは Gradle property で扱う
- 有効・無効の切り替えはコマンドラインの `-Pyosuga.siwc=true` か `gradle.properties` で行い、ソースコード中の定数では行わない
- 追記（#44 の実装後）: Decision の「`app` は SIWC の型を直接参照しない」「source set の小さな配線コードに閉じ込める」は、`app/src/main` についての制約とする。`app/src/siwcEnabled` には、登録の配線に加えて、SIWC 固有の設定 UI・ViewModel・文言を置いてよく、そこから SIWC モジュールの型を参照してよい。SIWC の設定 UI はアプリ共通のテーマと設定画面の枠に依存するため、SIWC モジュールへ移すとテーマを共有モジュールに切り出す必要が生じる。フラグが無効なビルドに SIWC の画面・文言・依存が入らないという ADR 0001 の要件は、source set の切り替えで満たせる。フラグで切り替える機能が増えた場合は、UI をモジュールへ移すかを改めて検討する
