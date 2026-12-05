package com.yutakobayashi.yosuga.siwc

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.UnknownHostException
import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** トークンエンドポイントが返した値。 */
class TokenResponse(
  val accessToken: String,
  /** 更新の応答で省略されたら `null`。その場合は手元の値を使い続ける。 */
  val refreshToken: String?,
  val expiresInSeconds: Long?,
  /** 空白区切りの付与スコープ。省略されたら `null`。 */
  val scope: String?,
  /** OpenID Connect の ID トークン。検証するまで中身を信用しない。省略されたら `null`。 */
  val idToken: String? = null,
) {
  override fun toString(): String = "TokenResponse(expiresInSeconds=$expiresInSeconds, scope=$scope)"
}

/** トークンエンドポイントの呼び出し結果。 */
sealed interface TokenResult {
  class Success(val response: TokenResponse) : TokenResult

  /** 4xx の応答。`error` は OAuth のエラーコード（`invalid_grant` など）。読めなければ `null`。 */
  data class Rejected(val statusCode: Int, val error: String?) : TokenResult

  /** 5xx、または 2xx でも本文を読めなかった応答。 */
  data class ServerError(val statusCode: Int) : TokenResult

  /** 応答を受け取れなかった。 */
  data object NetworkError : TokenResult
}

/**
 * 認可コードの交換とアクセストークンの更新を行う。
 *
 * 秘密の値（コード・verifier・トークン）は本文にだけ載せ、URL・例外メッセージ・ログに出さない。
 */
class SiwcTokenClient(
  private val endpoints: SiwcEndpoints = SiwcEndpoints.Default,
  private val timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
  private val diagnostics: SiwcNetworkDiagnostics = SiwcNetworkDiagnostics.Log,
  /** 名前を解決できなかったあと、送り直すまでに待つ時間。テストでは待たずに済ませる。 */
  private val unresolvedRetryMillis: List<Long> = UNRESOLVED_RETRY_MILLIS,
  private val sleep: (Long) -> Unit = Thread::sleep,
) {

  /**
   * 認可コードをトークンに交換する。
   *
   * 接続先の名前を解決できなかったときだけ、少し待って送り直す。承認中はブラウザが前面にあり、Android 15 以降は
   * 裏にあるアプリの通信を止める。アプリを前面に戻した直後は、まだ名前を解決できないことがある。名前を解決
   * できなければ、コードは相手に届いていないので、送り直しても 2 回使うことにはならない。応答を受け取れなかった
   * 失敗（送ったあとの切断や時間切れ）は、送り直さない。
   */
  fun exchangeCode(clientId: String, code: String, codeVerifier: String, redirectUri: String): TokenResult {
    val form =
      listOf(
        "grant_type" to "authorization_code",
        "client_id" to clientId,
        "code" to code,
        "code_verifier" to codeVerifier,
        "redirect_uri" to redirectUri,
        "resource" to Siwc.RESOURCE,
      )
    for (wait in unresolvedRetryMillis) {
      var unresolved = false
      val result = post(form) { unresolved = true }
      if (!unresolved) return result
      sleep(wait)
    }
    return post(form)
  }

  fun refresh(clientId: String, refreshToken: String): TokenResult =
    post(
      listOf(
        "grant_type" to "refresh_token",
        "client_id" to clientId,
        "refresh_token" to refreshToken,
        "resource" to Siwc.RESOURCE,
      )
    )

  /** [onUnresolved] は、接続先の名前を解決できずに失敗したときに呼ぶ。 */
  private fun post(form: List<Pair<String, String>>, onUnresolved: () -> Unit = {}): TokenResult {
    val body =
      form.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }.toByteArray(Charsets.UTF_8)
    val connection =
      try {
        URL(endpoints.tokenUrl).openConnection() as HttpURLConnection
      } catch (e: IOException) {
        diagnostics.failed(TOKEN_REQUEST, e)
        return TokenResult.NetworkError
      }
    return try {
      connection.requestMethod = "POST"
      connection.instanceFollowRedirects = false
      connection.useCaches = false
      connection.doOutput = true
      connection.connectTimeout = timeoutMillis
      connection.readTimeout = timeoutMillis
      connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
      connection.setRequestProperty("Accept", "application/json")
      connection.setFixedLengthStreamingMode(body.size)
      connection.outputStream.use { it.write(body) }
      val status = connection.responseCode
      val text =
        (if (status in 200..299) connection.inputStream else connection.errorStream)
          ?.bufferedReader(Charsets.UTF_8)
          ?.use { it.readText() }
      when (status) {
        in 200..299 -> parseSuccess(text)?.let(TokenResult::Success) ?: TokenResult.ServerError(status)
        in 400..499 -> TokenResult.Rejected(status, parseError(text))
        else -> TokenResult.ServerError(status)
      }
    } catch (e: IOException) {
      diagnostics.failed(TOKEN_REQUEST, e)
      if (e is UnknownHostException) onUnresolved()
      TokenResult.NetworkError
    } finally {
      connection.disconnect()
    }
  }

  companion object {
    const val DEFAULT_TIMEOUT_MILLIS = 15_000

    /** 名前を解決できなかったあとに待つ時間。合わせて 7.5 秒。前面に戻ってから通信が戻るまでの間を埋める。 */
    val UNRESOLVED_RETRY_MILLIS: List<Long> = listOf(500, 1_000, 2_000, 4_000)
    private const val TOKEN_REQUEST = "token request"

    private val json = Json { ignoreUnknownKeys = true }

    internal fun parseSuccess(text: String?): TokenResponse? {
      val obj = parseObject(text) ?: return null
      val accessToken = obj.string("access_token")?.takeIf { it.isNotEmpty() } ?: return null
      // 理解できない種類のトークンは使わない（RFC 6749 7.1）。`token_type` は必須で、大文字と小文字を区別しない（同 5.1）。
      if (!obj.string("token_type").equals("Bearer", ignoreCase = true)) return null
      return TokenResponse(
        accessToken = accessToken,
        refreshToken = obj.string("refresh_token")?.takeIf { it.isNotEmpty() },
        expiresInSeconds = (obj["expires_in"] as? JsonPrimitive)?.longOrNull,
        scope = obj.string("scope"),
        idToken = obj.string("id_token")?.takeIf { it.isNotEmpty() },
      )
    }

    /** `{"error": "invalid_grant"}`（RFC 6749）と `{"error": {"code": "..."}}` の両方を読む。 */
    internal fun parseError(text: String?): String? {
      val error = parseObject(text)?.get("error") ?: return null
      return when (error) {
        is JsonPrimitive -> error.contentOrNull
        is JsonObject -> error.string("code") ?: error.string("type")
        else -> null
      }
    }

    private fun parseObject(text: String?): JsonObject? =
      text?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
  }
}
