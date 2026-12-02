package dev.yutakobayashi.tansu.siwc

/**
 * Sign in with ChatGPT（SIWC）による認証。
 *
 * `app` は `tansu.siwc=true` でビルドしたときだけこのモジュールに依存し、配線コードからこの方式を登録する（ADR 0006）。
 * 認可の手順と観測値は docs/experiments/0001-siwc-reachability.md の E1 に従う。
 */
object Siwc {
  /** 認証方式の識別子。 */
  const val AUTH_METHOD_ID = "siwc"

  /** 認可の開始にだけ使う client_id。トークン交換と更新には、コールバックで返る発行済みの値を使う。 */
  internal const val DYNAMIC_CLIENT_ID = "dynamic_agent_client"

  internal const val AGENT_NAME = "tansu"

  internal const val RESOURCE = "https://api.openai.com/v1"

  /** これが付与されていなければ、ChatGPT のプランで API を呼べない。 */
  internal const val REQUIRED_SCOPE = "chatgpt.tokens.use.direct"

  internal val SCOPES =
    listOf("openid", "profile", "email", "offline_access", "resource.invoke", REQUIRED_SCOPE)
}

/** 認可サーバーの URL。テストではローカルのサーバーへ向ける。 */
class SiwcEndpoints(val authorizeUrl: String, val tokenUrl: String) {
  companion object {
    val Default =
      SiwcEndpoints(
        authorizeUrl = "https://auth.openai.com/api/accounts/authorize",
        tokenUrl = "https://auth.openai.com/api/accounts/oauth/token",
      )
  }
}
