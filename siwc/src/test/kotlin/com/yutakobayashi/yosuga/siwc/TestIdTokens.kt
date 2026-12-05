package com.yutakobayashi.yosuga.siwc

import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest

/** テストで ID トークンを発行する認可サーバーの鍵。 */
class TestIdTokens(val keyId: String = "test-key", bits: Int = 2048) {
  val keyPair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(bits) }.genKeyPair()

  /** この鍵だけを載せた JWKS。 */
  fun jwks(): JsonObject = buildJsonObject { put("keys", buildJsonArray { add(jwk()) }) }

  fun jwk(kid: String = keyId): JsonObject {
    val key = keyPair.public as RSAPublicKey
    return buildJsonObject {
      put("kty", "RSA")
      put("kid", kid)
      put("alg", "RS256")
      put("use", "sig")
      put("n", base64Url(key.modulus.toUnsignedBytes()))
      put("e", base64Url(key.publicExponent.toUnsignedBytes()))
    }
  }

  /** [claims] を RS256 で署名した JWT。[signWith] を変えると、JWKS に無い鍵で署名できる。 */
  fun sign(
    claims: Map<String, Any?>,
    header: Map<String, Any?> = mapOf("alg" to "RS256", "kid" to keyId, "typ" to "JWT"),
    signWith: KeyPair = keyPair,
  ): String {
    val input = "${base64Url(toJson(header).toByteArray())}.${base64Url(toJson(claims).toByteArray())}"
    val signature =
      Signature.getInstance("SHA256withRSA").run {
        initSign(signWith.private)
        update(input.toByteArray(Charsets.US_ASCII))
        sign()
      }
    return "$input.${base64Url(signature)}"
  }

  /** 検証を通る ID トークンのクレーム。[overrides] の値が `null` のキーは取り除く。 */
  fun claims(nonce: String, nowMillis: Long, overrides: Map<String, Any?> = emptyMap()): Map<String, Any?> {
    val now = nowMillis / 1000
    val base =
      mapOf(
        "iss" to ISSUER,
        "aud" to CLIENT_ID,
        "sub" to SUBJECT,
        "email" to EMAIL,
        "iat" to now,
        "exp" to now + 3600,
        "nonce" to nonce,
      )
    return (base + overrides).filterValues { it != null }
  }

  /** discovery と JWKS を返すサーバーにする。 */
  fun serveOidc(server: MockWebServer, jwks: () -> JsonObject = ::jwks) {
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse =
          when (request.path) {
            DISCOVERY_PATH ->
              MockResponse()
                .setBody(
                  buildJsonObject {
                      put("issuer", ISSUER)
                      put("jwks_uri", server.url(JWKS_PATH).toString())
                      put("revocation_endpoint", server.url(REVOCATION_PATH).toString())
                    }
                    .toString()
                )
            JWKS_PATH -> MockResponse().setBody(jwks().toString())
            // 公式のとおり、revoke の成功は空の 200。
            REVOCATION_PATH -> MockResponse()
            else -> MockResponse().setResponseCode(404)
          }
      }
  }

  companion object {
    const val ISSUER = "https://auth.openai.com"
    const val CLIENT_ID = "oaiapp_test"
    const val SUBJECT = "user-subject-1"
    const val EMAIL = "test-user@example.invalid"
    const val DISCOVERY_PATH = "/.well-known/openid-configuration"
    const val JWKS_PATH = "/jwks.json"
    const val REVOCATION_PATH = "/oauth/revoke"

    fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun BigInteger.toUnsignedBytes(): ByteArray {
      val bytes = toByteArray()
      return if (bytes.size > 1 && bytes[0] == 0.toByte()) bytes.copyOfRange(1, bytes.size) else bytes
    }

    private fun toJson(values: Map<String, Any?>): String =
      JsonObject(values.mapValues { (_, value) -> toElement(value) }).toString()

    private fun toElement(value: Any?): JsonElement =
      when (value) {
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is List<*> -> buildJsonArray { value.forEach { add(toElement(it)) } }
        else -> error("unsupported claim value: $value")
      }
  }
}
