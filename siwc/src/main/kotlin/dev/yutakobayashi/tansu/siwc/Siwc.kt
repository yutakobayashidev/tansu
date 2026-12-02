package dev.yutakobayashi.tansu.siwc

/**
 * Sign in with ChatGPT（SIWC）による認証。
 *
 * `app` は `tansu.siwc=true` でビルドしたときだけこのモジュールに依存し、配線コードからこの方式を登録する（ADR 0006）。
 */
object Siwc {
  /** 認証方式の識別子。 */
  const val AUTH_METHOD_ID = "siwc"

  /** 解析に使う Responses API。SIWC で使えるのはこの API だけである（実験記録 E1）。 */
  const val RESPONSES_URL = "https://api.openai.com/v1/responses"

  /** 既定のモデル。E2・E3 で画像入力と `json_schema` が通った slug。 */
  const val DEFAULT_MODEL = "gpt-6.2-sol"
}
