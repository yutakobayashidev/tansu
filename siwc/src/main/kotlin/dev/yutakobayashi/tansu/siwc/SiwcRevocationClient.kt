package dev.yutakobayashi.tansu.siwc

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** リフレッシュトークンの revoke の結果。 */
sealed interface RevocationResult {
  /** 200 が返った。すでに無効なトークンでも 200 が返る（公式 "End the renewable session"）。 */
  data object Revoked : RevocationResult

  /** 4xx。`error` は OAuth のエラーコード。読めなければ `null`。送り直しても結果は変わらない。 */
  data class Rejected(val statusCode: Int, val error: String?) : RevocationResult

  /**
   * discovery または revocation エンドポイントが 2xx 以外（4xx を除く）を返した。
   * discovery が 2xx でも `revocation_endpoint` を読めなければ、その状態コードで返す。
   */
  data class ServerError(val statusCode: Int) : RevocationResult

  /** 応答を受け取れなかった。 */
  data object NetworkError : RevocationResult
}

/**
 * サインアウトのとき、リフレッシュトークンを OpenAI の revocation エンドポイントで無効にする。
 *
 * エンドポイントは呼ぶたびに discovery の `revocation_endpoint` から読む。
 * 1 回だけ送り、再試行は呼び出し側（[SiwcSession.signOut]）が決める。トークンは本文にだけ載せ、URL・例外・ログに出さない。
 */
class SiwcRevocationClient(
  private val discoveryUrl: String = SiwcEndpoints.DISCOVERY_URL,
  private val timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
) {

  /** ブロッキングで通信する。IO 用のスレッドから呼ぶ。 */
  fun revoke(clientId: String, refreshToken: String): RevocationResult {
    val endpoint =
      when (val discovered = revocationEndpoint()) {
        is Discovered.Endpoint -> discovered.url
        is Discovered.Failed -> return discovered.result
      }
    val body =
      listOf("token" to refreshToken, "token_type_hint" to "refresh_token", "client_id" to clientId)
        .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        .toByteArray(Charsets.UTF_8)
    val connection = open(endpoint) ?: return RevocationResult.NetworkError
    return try {
      connection.requestMethod = "POST"
      connection.doOutput = true
      connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
      connection.setFixedLengthStreamingMode(body.size)
      connection.outputStream.use { it.write(body) }
      when (val status = connection.responseCode) {
        in 200..299 -> RevocationResult.Revoked
        in 400..499 ->
          RevocationResult.Rejected(status, SiwcTokenClient.parseError(connection.errorStream?.use(::readLimited)))
        else -> RevocationResult.ServerError(status)
      }
    } catch (_: IOException) {
      RevocationResult.NetworkError
    } finally {
      connection.disconnect()
    }
  }

  private sealed interface Discovered {
    class Endpoint(val url: String) : Discovered

    class Failed(val result: RevocationResult) : Discovered
  }

  private fun revocationEndpoint(): Discovered {
    val connection = open(discoveryUrl) ?: return Discovered.Failed(RevocationResult.NetworkError)
    return try {
      connection.requestMethod = "GET"
      val status = connection.responseCode
      if (status !in 200..299) return Discovered.Failed(RevocationResult.ServerError(status))
      val text = connection.inputStream.use(::readLimited)
      val url =
        text
          ?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
          ?.let { (it["revocation_endpoint"] as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }
          ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
      url?.let(Discovered::Endpoint) ?: Discovered.Failed(RevocationResult.ServerError(status))
    } catch (_: IOException) {
      Discovered.Failed(RevocationResult.NetworkError)
    } finally {
      connection.disconnect()
    }
  }

  private fun open(url: String): HttpURLConnection? =
    try {
      (URL(url).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        useCaches = false
        connectTimeout = timeoutMillis
        readTimeout = timeoutMillis
        setRequestProperty("Accept", "application/json")
      }
    } catch (_: IOException) {
      null
    }

  /** [MAX_BODY_BYTES] を超えたら `null`。 */
  private fun readLimited(input: java.io.InputStream): String? {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (true) {
      val read = input.read(buffer)
      if (read < 0) break
      out.write(buffer, 0, read)
      if (out.size() > MAX_BODY_BYTES) return null
    }
    return out.toString(Charsets.UTF_8.name())
  }

  companion object {
    const val DEFAULT_TIMEOUT_MILLIS = 10_000

    private const val MAX_BODY_BYTES = 1 shl 20

    private val json = Json { ignoreUnknownKeys = true }
  }
}
