package com.yutakobayashi.yosuga.siwc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthorizationRequestTest {
  @Test
  fun `S256 は RFC 7636 付録 B の値と一致する`() {
    assertEquals(
      "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
      AuthorizationRequest.s256("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
    )
  }

  @Test
  fun `初回の認可 URL は dynamic_agent_client と 127_0_0_1 の redirect_uri で始める`() {
    val request = AuthorizationRequest.create(HOST_ID)
    val url = request.authorizationUrl(REDIRECT_URI)

    assertTrue(url.startsWith("https://auth.openai.com/api/accounts/authorize?"))
    val query = queryOf(url)
    assertEquals("dynamic_agent_client", query["client_id"])
    assertEquals("yosuga", query["agent_name_hint"])
    assertEquals("code", query["response_type"])
    assertEquals("http://127.0.0.1:43210/auth/callback", query["redirect_uri"])
    assertEquals(
      "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct",
      query["scope"],
    )
    assertEquals("https://api.openai.com/v1", query["resource"])
    assertEquals(request.state, query["state"])
    assertEquals(request.nonce, query["nonce"])
    assertEquals(HOST_ID, query["ext_agent_host_id"])
    assertFalse(query.containsKey("id_token_hint"))
    assertFalse(query.containsKey("login_hint"))
    assertEquals("S256", query["code_challenge_method"])
    assertEquals(AuthorizationRequest.s256(request.codeVerifier), query["code_challenge"])
    assertFalse("verifier は URL に載せない", url.contains(request.codeVerifier))
  }

  @Test
  fun `保存済みの登録があれば発行済みの client_id で再認可し、agent_name_hint を送らない`() {
    val registration =
      SiwcCredentials(
        ISSUED_CLIENT_ID,
        tokens = null,
        account = SiwcAccount("https://auth.openai.com", "user-subject-1", "test-user@example.invalid"),
        idToken = "stored-id-token",
      )
    val query = queryOf(AuthorizationRequest.create(HOST_ID, registration).authorizationUrl(REDIRECT_URI))

    assertEquals(ISSUED_CLIENT_ID, query["client_id"])
    assertFalse(query.containsKey("agent_name_hint"))
    assertEquals(HOST_ID, query["ext_agent_host_id"])
    assertEquals("stored-id-token", query["id_token_hint"])
    assertEquals("test-user@example.invalid", query["login_hint"])
  }

  @Test
  fun `ID トークンもメールアドレスも無ければヒントを送らない`() {
    val query =
      queryOf(
        AuthorizationRequest.create(HOST_ID, SiwcCredentials(ISSUED_CLIENT_ID, tokens = null))
          .authorizationUrl(REDIRECT_URI)
      )

    assertEquals(ISSUED_CLIENT_ID, query["client_id"])
    assertFalse(query.containsKey("agent_name_hint"))
    assertFalse(query.containsKey("id_token_hint"))
    assertFalse(query.containsKey("login_hint"))
  }

  @Test
  fun `認可ごとに使い捨ての値を作り直し、端末の識別子は渡した値を使う`() {
    val first = AuthorizationRequest.create(HOST_ID)
    val second = AuthorizationRequest.create(HOST_ID)

    assertNotEquals(first.codeVerifier, second.codeVerifier)
    assertNotEquals(first.state, second.state)
    assertNotEquals(first.nonce, second.nonce)
    assertEquals(HOST_ID, second.hostId)
    assertTrue(first.codeVerifier.length in 43..128)
  }

  @Test
  fun `端末の識別子は urn_uuid の形で毎回違う値を作る`() {
    val first = AuthorizationRequest.newHostId()
    assertTrue(first.startsWith("urn:uuid:"))
    assertNotEquals(first, AuthorizationRequest.newHostId())
  }

  @Test
  fun `toString に秘密の値を出さない`() {
    val request = AuthorizationRequest.create(HOST_ID, SiwcCredentials(ISSUED_CLIENT_ID, tokens = null, idToken = "id-token"))
    assertFalse(request.toString().contains(request.codeVerifier))
    assertFalse(request.toString().contains(request.state))
    assertFalse(request.toString().contains(ISSUED_CLIENT_ID))
    assertFalse(request.toString().contains("id-token"))
  }

  private companion object {
    const val HOST_ID = "urn:uuid:00000000-0000-4000-8000-000000000001"
    const val ISSUED_CLIENT_ID = "oaiapp_test"
    const val REDIRECT_URI = "http://127.0.0.1:43210/auth/callback"
  }
}
