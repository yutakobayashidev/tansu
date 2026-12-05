package com.yutakobayashi.yosuga.siwc

import com.yutakobayashi.yosuga.siwc.TestIdTokens.Companion.CLIENT_ID
import com.yutakobayashi.yosuga.siwc.TestIdTokens.Companion.EMAIL
import com.yutakobayashi.yosuga.siwc.TestIdTokens.Companion.ISSUER
import com.yutakobayashi.yosuga.siwc.TestIdTokens.Companion.SUBJECT
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SiwcIdTokenVerifierTest {
  private val server = MockWebServer()
  private val tokens = TestIdTokens()
  private val now = 1_800_000_000_000L
  private val networkFailures = mutableListOf<String>()

  @Before
  fun setUp() {
    tokens.serveOidc(server)
    server.start()
  }

  @After
  fun tearDown() {
    server.shutdown()
  }

  private fun verifier() =
    SiwcIdTokenVerifier(
      server.url(TestIdTokens.DISCOVERY_PATH).toString(),
      diagnostics = { operation, _ -> networkFailures += operation },
    )

  private fun verify(idToken: String, nonce: String = NONCE, clientId: String = CLIENT_ID, nowMillis: Long = now) =
    verifier().verify(idToken, clientId, nonce, nowMillis)

  private fun valid(overrides: Map<String, Any?> = emptyMap()) = tokens.sign(tokens.claims(NONCE, now, overrides))

  private fun assertRejected(reason: IdTokenRejection, result: IdTokenVerification) =
    assertEquals(IdTokenVerification.Rejected(reason), result)

  @Test
  fun `正しいトークンなら issuer・sub・メールを返す`() {
    val result = verify(valid())

    val identity = (result as IdTokenVerification.Verified).identity
    assertEquals(ISSUER, identity.issuer)
    assertEquals(SUBJECT, identity.subject)
    assertEquals(EMAIL, identity.email)
    // discovery の jwks_uri から鍵を取る。
    assertEquals(TestIdTokens.DISCOVERY_PATH, server.takeRequest().path)
    assertEquals(TestIdTokens.JWKS_PATH, server.takeRequest().path)
  }

  @Test
  fun `メールが無くても検証できる`() {
    val identity = (verify(valid(mapOf("email" to null))) as IdTokenVerification.Verified).identity
    assertNull(identity.email)
  }

  @Test
  fun `aud が要素 1 つの配列なら azp なしで通す`() {
    assertTrue(verify(valid(mapOf("aud" to listOf(CLIENT_ID)))) is IdTokenVerification.Verified)
  }

  @Test
  fun `aud に client_id 以外が混ざれば、azp が client_id でも拒否する（OIDC Core 3_1_3_7）`() {
    val audiences = listOf("other", CLIENT_ID)
    assertTrue(verify(valid(mapOf("aud" to listOf(CLIENT_ID), "azp" to CLIENT_ID))) is IdTokenVerification.Verified)
    assertRejected(IdTokenRejection.AudienceMismatch, verify(valid(mapOf("aud" to audiences, "azp" to CLIENT_ID))))
    assertRejected(IdTokenRejection.AudienceMismatch, verify(valid(mapOf("aud" to audiences))))
    assertRejected(IdTokenRejection.AudienceMismatch, verify(valid(mapOf("aud" to audiences, "azp" to "other"))))
  }

  @Test
  fun `discovery の issuer が期待する値と違えば、その鍵を使わない（OIDC Discovery 4_3）`() {
    val verifier =
      SiwcIdTokenVerifier(
        server.url(TestIdTokens.DISCOVERY_PATH).toString(),
        expectedIssuer = "https://issuer.example.invalid",
        diagnostics = { _, _ -> },
      )

    assertEquals(IdTokenVerification.ServerError(200), verifier.verify(valid(), CLIENT_ID, NONCE, now))
  }

  @Test
  fun `discovery が https のとき、http のエンドポイントは使わない（RFC 7009 2）`() {
    val discovery = "https://auth.openai.com/.well-known/openid-configuration"
    assertTrue(SiwcEndpoints.isAllowedEndpoint("https://auth.openai.com/oauth/revoke", discovery))
    assertFalse(SiwcEndpoints.isAllowedEndpoint("http://auth.openai.com/oauth/revoke", discovery))
    assertFalse(SiwcEndpoints.isAllowedEndpoint("ftp://auth.openai.com/x", discovery))
    assertTrue(SiwcEndpoints.isAllowedEndpoint("http://127.0.0.1:1/jwks", "http://127.0.0.1:1/.well-known/openid-configuration"))
  }

  @Test
  fun `azp があれば client_id と一致しなければ拒否する`() {
    assertTrue(verify(valid(mapOf("azp" to CLIENT_ID))) is IdTokenVerification.Verified)
    assertRejected(IdTokenRejection.AudienceMismatch, verify(valid(mapOf("azp" to "oaiapp_other"))))
  }

  @Test
  fun `JWKS に無い鍵で署名したトークンは署名不正にする`() {
    val other = TestIdTokens()
    assertRejected(
      IdTokenRejection.BadSignature,
      verify(tokens.sign(tokens.claims(NONCE, now), signWith = other.keyPair)),
    )
  }

  @Test
  fun `署名の後で書き換えたクレームは署名不正にする`() {
    val (header, _, signature) = valid().split('.')
    val forged = TestIdTokens.base64Url(
      """{"iss":"$ISSUER","aud":"$CLIENT_ID","sub":"attacker","iat":${now / 1000},"exp":${now / 1000 + 3600},"nonce":"$NONCE"}"""
        .toByteArray()
    )
    assertRejected(IdTokenRejection.BadSignature, verify("$header.$forged.$signature"))
  }

  @Test
  fun `RS256 以外と kid の無いヘッダーは取得せずに拒否する`() {
    val claims = tokens.claims(NONCE, now)
    assertRejected(
      IdTokenRejection.UnsupportedHeader,
      verify(tokens.sign(claims, header = mapOf("alg" to "HS256", "kid" to tokens.keyId))),
    )
    assertRejected(IdTokenRejection.UnsupportedHeader, verify(tokens.sign(claims, header = mapOf("alg" to "RS256"))))
    assertEquals(0, server.requestCount)
  }

  @Test
  fun `JWT として読めなければ拒否する`() {
    assertRejected(IdTokenRejection.Malformed, verify("not-a-jwt"))
    assertRejected(IdTokenRejection.Malformed, verify("a.b"))
    assertRejected(IdTokenRejection.Malformed, verify("@@.@@.@@"))
  }

  @Test
  fun `kid が JWKS に無ければ拒否する`() {
    val token = tokens.sign(tokens.claims(NONCE, now), header = mapOf("alg" to "RS256", "kid" to "rotated"))
    assertRejected(IdTokenRejection.UnknownKey, verify(token))
  }

  @Test
  fun `同じ kid の鍵が複数あれば拒否する`() {
    server.shutdown()
    val duplicated = MockWebServer()
    tokens.serveOidc(duplicated) {
      buildJsonObject { put("keys", buildJsonArray { add(tokens.jwk()); add(tokens.jwk()) }) }
    }
    duplicated.start()
    try {
      val result =
        SiwcIdTokenVerifier(duplicated.url(TestIdTokens.DISCOVERY_PATH).toString())
          .verify(valid(), CLIENT_ID, NONCE, now)
      assertRejected(IdTokenRejection.UnknownKey, result)
    } finally {
      duplicated.shutdown()
    }
  }

  @Test
  fun `2048 ビット未満の鍵は使わない`() {
    server.shutdown()
    val weak = TestIdTokens(bits = 1024)
    val weakServer = MockWebServer()
    weak.serveOidc(weakServer)
    weakServer.start()
    try {
      val result =
        SiwcIdTokenVerifier(weakServer.url(TestIdTokens.DISCOVERY_PATH).toString())
          .verify(weak.sign(weak.claims(NONCE, now)), CLIENT_ID, NONCE, now)
      assertRejected(IdTokenRejection.UnknownKey, result)
    } finally {
      weakServer.shutdown()
    }
  }

  @Test
  fun `iss が discovery の issuer と一致しなければ拒否する`() {
    assertRejected(IdTokenRejection.IssuerMismatch, verify(valid(mapOf("iss" to "https://auth.openai.com/"))))
  }

  @Test
  fun `aud が発行済みの client_id でなければ拒否する`() {
    assertRejected(IdTokenRejection.AudienceMismatch, verify(valid(mapOf("aud" to "oaiapp_other"))))
    assertRejected(IdTokenRejection.AudienceMismatch, verify(valid(), clientId = "oaiapp_other"))
  }

  @Test
  fun `期限切れは許容誤差を過ぎたら拒否する`() {
    val nowSeconds = now / 1000
    val expired = valid(mapOf("iat" to nowSeconds - 3600, "exp" to nowSeconds - SiwcIdTokenVerifier.CLOCK_SKEW_SECONDS))
    assertRejected(IdTokenRejection.Expired, verify(expired))
    val withinSkew = valid(mapOf("iat" to nowSeconds - 3600, "exp" to nowSeconds - 1))
    assertTrue(verify(withinSkew) is IdTokenVerification.Verified)
    assertRejected(IdTokenRejection.Expired, verify(valid(mapOf("exp" to null))))
    assertRejected(IdTokenRejection.Expired, verify(valid(mapOf("exp" to "${nowSeconds + 3600}"))))
  }

  @Test
  fun `iat が無い、または未来なら拒否する`() {
    assertRejected(IdTokenRejection.InvalidIssuedAt, verify(valid(mapOf("iat" to null))))
    assertRejected(IdTokenRejection.InvalidIssuedAt, verify(valid(mapOf("iat" to now / 1000 + 60))))
  }

  @Test
  fun `nbf が未来なら拒否する`() {
    assertRejected(IdTokenRejection.NotYetValid, verify(valid(mapOf("nbf" to now / 1000 + 60))))
  }

  @Test
  fun `nonce がこの試行の値と一致しなければ拒否する`() {
    assertRejected(IdTokenRejection.NonceMismatch, verify(valid(), nonce = "another-attempt"))
    assertRejected(IdTokenRejection.NonceMismatch, verify(valid(mapOf("nonce" to null))))
    assertRejected(IdTokenRejection.NonceMismatch, verify(tokens.sign(tokens.claims("", now)), nonce = ""))
  }

  @Test
  fun `sub が無い、または空なら拒否する`() {
    assertRejected(IdTokenRejection.MissingSubject, verify(valid(mapOf("sub" to null))))
    assertRejected(IdTokenRejection.MissingSubject, verify(valid(mapOf("sub" to " "))))
  }

  @Test
  fun `sid が空なら拒否する`() {
    assertRejected(IdTokenRejection.InvalidSessionId, verify(valid(mapOf("sid" to ""))))
    assertTrue(verify(valid(mapOf("sid" to "session-1"))) is IdTokenVerification.Verified)
  }

  @Test
  fun `discovery を取得できなければサーバーエラーにする`() {
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(503)
      }
    assertEquals(IdTokenVerification.ServerError(503), verify(valid()))
  }

  @Test
  fun `接続できなければ通信エラーにする`() {
    val token = valid()
    server.shutdown()
    assertEquals(IdTokenVerification.NetworkError, verify(token))
    assertEquals(1, networkFailures.size)
  }

  @Test
  fun `toString にアカウントの値を出さない`() {
    val identity = (verify(valid()) as IdTokenVerification.Verified).identity
    assertFalse(identity.toString().contains(SUBJECT))
    assertFalse(identity.toString().contains(EMAIL))
  }

  private companion object {
    const val NONCE = "nonce-for-this-attempt"
  }
}
