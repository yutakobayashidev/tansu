package dev.yutakobayashi.tansu.siwc

/**
 * Sign in with ChatGPT（SIWC）による認証。
 *
 * `app` は `tansu.siwc=true` でビルドしたときだけこのモジュールに依存し、配線コードからこの方式を登録する（ADR 0006）。
 */
object Siwc {
  /** 認証方式の識別子。 */
  const val AUTH_METHOD_ID = "siwc"
}
