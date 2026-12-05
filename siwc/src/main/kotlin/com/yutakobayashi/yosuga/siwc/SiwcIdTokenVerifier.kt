package com.yutakobayashi.yosuga.siwc

import java.io.IOException
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** 署名と主要なクレームを検証した ID トークンから取り出した、アカウントの識別情報。 */
class SiwcIdentity(
  /** ID トークンの `iss`。discovery の `issuer` と一致したもの。 */
  val issuer: String,
  /** ID トークンの `sub`。アカウントの識別子として使う。 */
  val subject: String,
  /** 表示用のメール。ID トークンに無ければ `null`。 */
  val email: String?,
) {
  override fun toString(): String = "SiwcIdentity(issuer=$issuer, subject=***, email=***)"
}

/** ID トークンを受け付けなかった理由。トークンやクレームの値は持たない。 */
enum class IdTokenRejection {
  /** トークン応答に `id_token` が無い。 */
  Missing,

  /** JWT として読めない。 */
  Malformed,

  /** ヘッダーの `alg` が RS256 でない、または `kid` が無い。 */
  UnsupportedHeader,

  /** `kid` に対応する鍵が JWKS に無い、または鍵が条件を満たさない。 */
  UnknownKey,

  BadSignature,
  IssuerMismatch,
  AudienceMismatch,
  Expired,

  /** `iat` が無い、または未来の時刻。 */
  InvalidIssuedAt,

  /** `nbf` が未来の時刻。 */
  NotYetValid,
  NonceMismatch,
  MissingSubject,

  /** `sid` があるのに空、または文字列でない。 */
  InvalidSessionId,
}

/** ID トークンの検証結果。 */
sealed interface IdTokenVerification {
  class Verified(val identity: SiwcIdentity) : IdTokenVerification

  data class Rejected(val reason: IdTokenRejection) : IdTokenVerification

  /** discovery または JWKS の取得で、2xx でない応答か読めない本文が返った。 */
  data class ServerError(val statusCode: Int) : IdTokenVerification

  data object NetworkError : IdTokenVerification
}

/**
 * OpenID Connect の ID トークンを検証する。
 *
 * discovery の `issuer` と `jwks_uri` を取得し、JWKS の RSA 公開鍵で RS256 の署名を確かめてから、
 * `iss`・`aud`・`exp`・`iat`・`nonce`・`sub` を確かめる（公式の "On your website" §6 の例に従う）。
 * 鍵はトークンのヘッダー（`jku` など）ではなく、設定した discovery の `jwks_uri` からだけ取る。
 * サインインのたびに取得し直し、キャッシュしない。トークンの値は URL・例外・ログに出さない。
 */
class SiwcIdTokenVerifier(
  private val discoveryUrl: String = SiwcEndpoints.Default.discoveryUrl,
  private val timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
  /** discovery が返すはずの `issuer`。 */
  private val expectedIssuer: String = SiwcEndpoints.ISSUER,
  private val diagnostics: SiwcNetworkDiagnostics = SiwcNetworkDiagnostics.Log,
) {

  /** ブロッキングで通信する。IO 用のスレッドから呼ぶ。 */
  fun verify(idToken: String, clientId: String, expectedNonce: String, nowMillis: Long): IdTokenVerification {
    val jwt = ParsedJwt.parse(idToken) ?: return IdTokenVerification.Rejected(IdTokenRejection.Malformed)
    if (jwt.algorithm != ALGORITHM || jwt.keyId.isNullOrBlank()) {
      return IdTokenVerification.Rejected(IdTokenRejection.UnsupportedHeader)
    }
    val discovery =
      when (val fetched = getJson(discoveryUrl)) {
        is Fetched.Body -> fetched.json
        is Fetched.Failed -> return fetched.toVerification()
      }
    val issuer = discovery.string("issuer")?.takeIf { it.isNotBlank() }
    val jwksUri = discovery.string("jwks_uri")?.takeIf { it.isNotBlank() }
    if (issuer == null || jwksUri == null) return IdTokenVerification.ServerError(HttpURLConnection.HTTP_OK)
    // discovery の `issuer` は期待する値と一致しなければならない（OpenID Connect Discovery 4.3）。
    // `jwks_uri` は `https` でなければならない（同 3）。満たさない discovery の鍵は使わない。
    if (issuer != expectedIssuer || !SiwcEndpoints.isAllowedEndpoint(jwksUri, discoveryUrl)) {
      return IdTokenVerification.ServerError(HttpURLConnection.HTTP_OK)
    }
    val jwks =
      when (val fetched = getJson(jwksUri)) {
        is Fetched.Body -> fetched.json
        is Fetched.Failed -> return fetched.toVerification()
      }
    return validate(jwt, issuer, jwks, clientId, expectedNonce, nowMillis)
  }

  private sealed interface Fetched {
    class Body(val json: JsonObject) : Fetched

    class Failed(val statusCode: Int?) : Fetched {
      fun toVerification(): IdTokenVerification =
        statusCode?.let(IdTokenVerification::ServerError) ?: IdTokenVerification.NetworkError
    }
  }

  private fun getJson(url: String): Fetched {
    val connection =
      try {
        URL(url).openConnection() as HttpURLConnection
      } catch (e: IOException) {
        diagnostics.failed(KEY_REQUEST, e)
        return Fetched.Failed(null)
      } catch (_: IllegalArgumentException) {
        return Fetched.Failed(HttpURLConnection.HTTP_OK)
      }
    return try {
      connection.requestMethod = "GET"
      connection.instanceFollowRedirects = false
      connection.useCaches = false
      connection.connectTimeout = timeoutMillis
      connection.readTimeout = timeoutMillis
      connection.setRequestProperty("Accept", "application/json")
      val status = connection.responseCode
      if (status !in 200..299) return Fetched.Failed(status)
      val text = connection.inputStream.use(::readLimited) ?: return Fetched.Failed(status)
      parseObject(text)?.let(Fetched::Body) ?: Fetched.Failed(status)
    } catch (e: IOException) {
      diagnostics.failed(KEY_REQUEST, e)
      Fetched.Failed(null)
    } finally {
      connection.disconnect()
    }
  }

  /** [MAX_BODY_BYTES] を超えたら `null`。`InputStream.readNBytes` は API 33 からなので使わない。 */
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

  /** デコードしただけで、まだ信用していない JWT。 */
  internal class ParsedJwt(
    val header: JsonObject,
    val claims: JsonObject,
    val signingInput: ByteArray,
    val signature: ByteArray,
  ) {
    val algorithm: String?
      get() = header.string("alg")

    val keyId: String?
      get() = header.string("kid")

    companion object {
      fun parse(token: String): ParsedJwt? {
        val parts = token.split('.')
        if (parts.size != 3 || parts.any { it.isEmpty() }) return null
        val decoder = Base64.getUrlDecoder()
        return try {
          val header = parseObject(String(decoder.decode(parts[0]), Charsets.UTF_8)) ?: return null
          val claims = parseObject(String(decoder.decode(parts[1]), Charsets.UTF_8)) ?: return null
          ParsedJwt(header, claims, "${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII), decoder.decode(parts[2]))
        } catch (_: IllegalArgumentException) {
          null
        }
      }
    }
  }

  companion object {
    const val DEFAULT_TIMEOUT_MILLIS = 5_000

    /** `exp`・`iat`・`nbf` の判定で許す時計のずれ。公式の例と同じ 5 秒。 */
    const val CLOCK_SKEW_SECONDS = 5L

    private const val KEY_REQUEST = "ID token discovery or JWKS request"
    private const val ALGORITHM = "RS256"
    private const val MAX_BODY_BYTES = 1 shl 20
    private const val MIN_MODULUS_BITS = 2048

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 取得済みの [issuer] と [jwks] で、[jwt] を検証する。
     *
     * 署名を確かめる前にクレームを判定に使わない。署名が通らないトークンは、中身にかかわらず [IdTokenRejection.BadSignature] にする。
     */
    internal fun validate(
      jwt: ParsedJwt,
      issuer: String,
      jwks: JsonObject,
      clientId: String,
      expectedNonce: String,
      nowMillis: Long,
    ): IdTokenVerification {
      fun rejected(reason: IdTokenRejection) = IdTokenVerification.Rejected(reason)

      if (jwt.algorithm != ALGORITHM) return rejected(IdTokenRejection.UnsupportedHeader)
      val keyId = jwt.keyId?.takeIf { it.isNotBlank() } ?: return rejected(IdTokenRejection.UnsupportedHeader)
      val key = selectKey(jwks, keyId) ?: return rejected(IdTokenRejection.UnknownKey)
      val signatureValid =
        try {
          Signature.getInstance("SHA256withRSA").run {
            initVerify(key)
            update(jwt.signingInput)
            verify(jwt.signature)
          }
        } catch (_: GeneralSecurityException) {
          false
        }
      if (!signatureValid) return rejected(IdTokenRejection.BadSignature)

      val claims = jwt.claims
      if (claims.string("iss") != issuer) return rejected(IdTokenRejection.IssuerMismatch)
      val audience =
        when (val aud = claims["aud"]) {
          is JsonPrimitive -> listOfNotNull(aud.stringOrNull())
          is JsonArray -> aud.mapNotNull { (it as? JsonPrimitive)?.stringOrNull() }
          else -> emptyList()
        }
      // `aud` に信頼していない値が混ざるトークンは拒否する（OIDC Core 3.1.3.7 の 3）。信頼するのは発行済みの client_id だけ。
      if (clientId !in audience || audience.any { it != clientId }) return rejected(IdTokenRejection.AudienceMismatch)
      // OIDC Core 3.1.3.7 と公式の C#・Ruby の検証例に合わせる: `aud` が複数か `azp` があれば、`azp` は発行済みの client_id。
      if ((audience.size > 1 || claims.containsKey("azp")) && claims.string("azp") != clientId) {
        return rejected(IdTokenRejection.AudienceMismatch)
      }
      val nowSeconds = Math.floorDiv(nowMillis, 1000L)
      val expiresAt = claims.number("exp") ?: return rejected(IdTokenRejection.Expired)
      if (nowSeconds >= expiresAt + CLOCK_SKEW_SECONDS) return rejected(IdTokenRejection.Expired)
      val issuedAt = claims.number("iat") ?: return rejected(IdTokenRejection.InvalidIssuedAt)
      if (issuedAt > nowSeconds + CLOCK_SKEW_SECONDS) return rejected(IdTokenRejection.InvalidIssuedAt)
      if (claims.containsKey("nbf")) {
        val notBefore = claims.number("nbf") ?: return rejected(IdTokenRejection.NotYetValid)
        if (notBefore > nowSeconds + CLOCK_SKEW_SECONDS) return rejected(IdTokenRejection.NotYetValid)
      }
      val nonce = claims.string("nonce")
      if (
        expectedNonce.isEmpty() ||
          nonce == null ||
          !MessageDigest.isEqual(nonce.toByteArray(Charsets.UTF_8), expectedNonce.toByteArray(Charsets.UTF_8))
      ) {
        return rejected(IdTokenRejection.NonceMismatch)
      }
      val subject = claims.string("sub")?.takeIf { it.isNotBlank() } ?: return rejected(IdTokenRejection.MissingSubject)
      if (claims.containsKey("sid") && claims.string("sid").isNullOrBlank()) {
        return rejected(IdTokenRejection.InvalidSessionId)
      }
      val email = claims.string("email")?.takeIf { it.isNotBlank() }
      return IdTokenVerification.Verified(SiwcIdentity(issuer, subject, email))
    }

    /**
     * JWKS から [keyId] の RSA 署名鍵を 1 つだけ選ぶ。同じ `kid` が複数ある、または鍵が条件を満たさなければ `null`。
     */
    private fun selectKey(jwks: JsonObject, keyId: String): RSAPublicKey? {
      val keys = jwks["keys"] as? JsonArray ?: return null
      val matching = keys.mapNotNull { it as? JsonObject }.filter { it.string("kid") == keyId }
      val key = matching.singleOrNull() ?: return null
      if (key.string("kty") != "RSA") return null
      if (key.containsKey("alg") && key.string("alg") != ALGORITHM) return null
      if (key.containsKey("use") && key.string("use") != "sig") return null
      val decoder = Base64.getUrlDecoder()
      return try {
        val modulus = BigInteger(1, decoder.decode(key.string("n") ?: return null))
        val exponentBytes = decoder.decode(key.string("e") ?: return null)
        if (exponentBytes.isEmpty() || exponentBytes.size > 4) return null
        val exponent = BigInteger(1, exponentBytes)
        if (
          modulus.bitLength() < MIN_MODULUS_BITS ||
            exponent < BigInteger.valueOf(3) ||
            exponent > BigInteger.valueOf(Int.MAX_VALUE.toLong()) ||
            !exponent.testBit(0)
        ) {
          return null
        }
        KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, exponent)) as RSAPublicKey
      } catch (_: IllegalArgumentException) {
        null
      } catch (_: GeneralSecurityException) {
        null
      }
    }

    private fun parseObject(text: String): JsonObject? =
      runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.stringOrNull()

    /** JSON の数値（文字列でないもの）を秒として読む。小数は切り捨てる。 */
    private fun JsonObject.number(key: String): Long? {
      val value = get(key) as? JsonPrimitive ?: return null
      if (value.isString) return null
      return value.longOrNull ?: value.doubleOrNull?.takeIf { it.isFinite() }?.toLong()
    }

    private fun JsonPrimitive.stringOrNull(): String? = if (isString) contentOrNull else null
  }
}
