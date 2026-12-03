package dev.yutakobayashi.tansu.siwc

import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/**
 * 1 回の認可に使う使い捨ての値。
 *
 * `codeVerifier`・`state`・`nonce` はプロセスのメモリにだけ置き、保存もログ出力もしない。
 */
class AuthorizationRequest(
  val codeVerifier: String,
  val state: String,
  val nonce: String,
  /** 端末上のエージェント（tansu）を区別する ID。認可ごとに作り直す。 */
  val hostId: String,
) {
  /** [codeVerifier] の SHA-256 を Base64url（パディングなし）にした値（RFC 7636 の S256）。 */
  val codeChallenge: String
    get() = s256(codeVerifier)

  /**
   * `redirectUri` は [LoopbackCallbackServer.redirectUri] の値を渡す。
   *
   * @param clientId 初回は `dynamic_agent_client`。もう一度許可を求めるときは保存済みの発行済み client_id を渡す。
   * @param requestConsent 同意画面を出させる（`prompt=consent`）。プランの利用をもう一度許可してもらうときだけ使い、
   *   通常のサインインでは付けない。スコープは毎回すべて要求する。
   */
  fun authorizationUrl(
    redirectUri: String,
    endpoints: SiwcEndpoints = SiwcEndpoints.Default,
    clientId: String = Siwc.DYNAMIC_CLIENT_ID,
    requestConsent: Boolean = false,
  ): String {
    val params =
      listOf(
        "client_id" to clientId,
        "agent_name_hint" to Siwc.AGENT_NAME,
        "ext_agent_host_id" to hostId,
        "response_type" to "code",
        "redirect_uri" to redirectUri,
        "scope" to Siwc.SCOPES.joinToString(" "),
        "resource" to Siwc.RESOURCE,
        "state" to state,
        "nonce" to nonce,
        "code_challenge_method" to "S256",
        "code_challenge" to codeChallenge,
      ) + if (requestConsent) listOf("prompt" to "consent") else emptyList()
    return endpoints.authorizeUrl + "?" + params.joinToString("&") { (k, v) -> "$k=${encode(v)}" }
  }

  override fun toString(): String = "AuthorizationRequest(***)"

  companion object {
    private val random = SecureRandom()

    fun create(): AuthorizationRequest =
      AuthorizationRequest(
        // 48 バイトは Base64url で 64 文字になり、RFC 7636 の 43–128 文字に収まる。
        codeVerifier = randomToken(48),
        state = randomToken(24),
        nonce = randomToken(24),
        hostId = "urn:uuid:${UUID.randomUUID()}",
      )

    internal fun s256(verifier: String): String =
      base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    private fun randomToken(bytes: Int): String = base64Url(ByteArray(bytes).also(random::nextBytes))

    private fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    // URLEncoder は空白を `+` にする。scope の区切りは `+` でも `%20` でも受け付けられるが、
    // ほかの値と揃えて `%20` にする。
    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
  }
}
