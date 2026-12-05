package com.yutakobayashi.yosuga.siwc

/**
 * Sign in with ChatGPT（SIWC）による認証。
 *
 * `app` は `yosuga.siwc=true` でビルドしたときだけこのモジュールに依存し、配線コードからこの方式を登録する（ADR 0006）。
 * 認可の手順と観測値は docs/experiments/0001-siwc-reachability.md の E1 に従う。
 */
object Siwc {
  /** 認証方式の識別子。 */
  const val AUTH_METHOD_ID = "siwc"

  /** 解析に使う Responses API。SIWC で使えるのはこの API だけである（実験記録 E1）。 */
  const val RESPONSES_URL = "https://api.openai.com/v1/responses"

  /** 既定のモデル。E2・E3 で画像入力と `json_schema` が通った slug。 */
  const val DEFAULT_MODEL = "gpt-6.2-sol"

  /** 認可の開始にだけ使う client_id。トークン交換と更新には、コールバックで返る発行済みの値を使う。 */
  internal const val DYNAMIC_CLIENT_ID = "dynamic_agent_client"

  internal const val AGENT_NAME = "yosuga"

  internal const val RESOURCE = "https://api.openai.com/v1"

  /** これが付与されていなければ、ChatGPT のプランで API を呼べない。 */
  internal const val REQUIRED_SCOPE = "chatgpt.tokens.use.direct"

  internal val SCOPES =
    listOf("openid", "profile", "email", "offline_access", "resource.invoke", REQUIRED_SCOPE)
}

/** 認可サーバーの URL。テストではローカルのサーバーへ向ける。 */
class SiwcEndpoints(
  val authorizeUrl: String,
  val tokenUrl: String,
  /** OpenID Connect の discovery。ID トークンの検証に使う `issuer` と `jwks_uri` をここから読む。 */
  val discoveryUrl: String = DISCOVERY_URL,
  /** discovery が返すはずの `issuer`。違う値を返す discovery は使わない（OpenID Connect Discovery 4.3）。 */
  val issuer: String = ISSUER,
) {
  companion object {
    const val ISSUER = "https://auth.openai.com"
    const val DISCOVERY_URL = "$ISSUER/.well-known/openid-configuration"

    /**
     * discovery が返したエンドポイントの URL を使ってよいか。`https` だけを使う
     * （RFC 7009 2、OpenID Connect Discovery 3 の `jwks_uri`）。
     * discovery 自体が `http` のとき（テストの偽サーバー）だけ `http` も受け付ける。
     */
    internal fun isAllowedEndpoint(url: String, discoveryUrl: String): Boolean =
      url.startsWith("https://") || (!discoveryUrl.startsWith("https://") && url.startsWith("http://"))


    val Default =
      SiwcEndpoints(
        authorizeUrl = "https://auth.openai.com/api/accounts/authorize",
        tokenUrl = "https://auth.openai.com/api/accounts/oauth/token",
      )
  }
}
