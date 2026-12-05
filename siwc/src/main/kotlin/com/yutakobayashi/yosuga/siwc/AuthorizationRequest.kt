package com.yutakobayashi.yosuga.siwc

import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/**
 * 1 回の認可の内容。
 *
 * `codeVerifier`・`state`・`nonce` は認可ごとに作る使い捨ての値で、プロセスのメモリにだけ置き、保存もログ出力もしない。
 * 認可 URL には発行済みの client_id と ID トークンが載るので、URL もログに出さない。
 */
class AuthorizationRequest(
  val codeVerifier: String,
  val state: String,
  val nonce: String,
  /** 端末（このインストール）の `ext_agent_host_id`。保存済みの値を使い、認可ごとには作り直さない。 */
  val hostId: String,
  /** 送る client_id。初回の登録は [Siwc.DYNAMIC_CLIENT_ID]、再認可は発行済みの値。 */
  val clientId: String = Siwc.DYNAMIC_CLIENT_ID,
  /** 再認可で送る `id_token_hint`。 */
  val idTokenHint: String? = null,
  /** 再認可で送る `login_hint`（メールアドレス）。 */
  val loginHint: String? = null,
  /** 同意画面を出させる（`prompt=consent`）。プランの利用をもう一度許可してもらうときだけ使う。 */
  val requestConsent: Boolean = false,
) {
  /** `dynamic_agent_client` で新しく登録する認可か。 */
  val isRegistration: Boolean
    get() = clientId == Siwc.DYNAMIC_CLIENT_ID

  /** [codeVerifier] の SHA-256 を Base64url（パディングなし）にした値（RFC 7636 の S256）。 */
  val codeChallenge: String
    get() = s256(codeVerifier)

  /** `redirectUri` は [LoopbackCallbackServer.redirectUri] の値を渡す。 */
  fun authorizationUrl(redirectUri: String, endpoints: SiwcEndpoints = SiwcEndpoints.Default): String {
    val params = buildList {
      add("client_id" to clientId)
      // 名前の候補は初回の登録でだけ送る。再認可では送らない。
      if (isRegistration) add("agent_name_hint" to Siwc.AGENT_NAME)
      add("ext_agent_host_id" to hostId)
      idTokenHint?.let { add("id_token_hint" to it) }
      loginHint?.let { add("login_hint" to it) }
      add("response_type" to "code")
      add("redirect_uri" to redirectUri)
      add("scope" to Siwc.SCOPES.joinToString(" "))
      add("resource" to Siwc.RESOURCE)
      add("state" to state)
      add("nonce" to nonce)
      add("code_challenge_method" to "S256")
      add("code_challenge" to codeChallenge)
      // 同意画面はプランの利用をもう一度許可してもらうときだけ出させる。スコープは毎回すべて要求する。
      if (requestConsent) add("prompt" to "consent")
    }
    return endpoints.authorizeUrl + "?" + params.joinToString("&") { (k, v) -> "$k=${encode(v)}" }
  }

  override fun toString(): String = "AuthorizationRequest(***)"

  companion object {
    private val random = SecureRandom()

    /**
     * [registration] が `null` なら `dynamic_agent_client` で新しく登録する。
     * あれば発行済みの client_id で再認可し、残っている ID トークンとメールアドレスをヒントとして送る。
     */
    fun create(
      hostId: String,
      registration: SiwcCredentials? = null,
      requestConsent: Boolean = false,
    ): AuthorizationRequest =
      AuthorizationRequest(
        // 48 バイトは Base64url で 64 文字になり、RFC 7636 の 43–128 文字に収まる。
        codeVerifier = randomToken(48),
        state = randomToken(24),
        nonce = randomToken(24),
        hostId = hostId,
        clientId = registration?.clientId ?: Siwc.DYNAMIC_CLIENT_ID,
        idTokenHint = registration?.idToken,
        loginHint = registration?.account?.email,
        requestConsent = requestConsent,
      )

    /** 端末の `ext_agent_host_id` を新しく作る。 */
    fun newHostId(): String = "urn:uuid:${UUID.randomUUID()}"

    internal fun s256(verifier: String): String =
      base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    private fun randomToken(bytes: Int): String = base64Url(ByteArray(bytes).also(random::nextBytes))

    private fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    // URLEncoder は空白を `+` にする。scope の区切りは `+` でも `%20` でも受け付けられるが、
    // ほかの値と揃えて `%20` にする。
    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
  }
}
