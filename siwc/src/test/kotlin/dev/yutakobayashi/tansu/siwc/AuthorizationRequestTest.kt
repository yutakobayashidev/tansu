package dev.yutakobayashi.tansu.siwc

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
  fun `認可 URL は dynamic_agent_client と 127_0_0_1 の redirect_uri で始める`() {
    val request = AuthorizationRequest.create()
    val url = request.authorizationUrl("http://127.0.0.1:43210/auth/callback")

    assertTrue(url.startsWith("https://auth.openai.com/api/accounts/authorize?"))
    val query = queryOf(url)
    assertEquals("dynamic_agent_client", query["client_id"])
    assertEquals("tansu", query["agent_name_hint"])
    assertEquals("code", query["response_type"])
    assertEquals("http://127.0.0.1:43210/auth/callback", query["redirect_uri"])
    assertEquals(
      "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct",
      query["scope"],
    )
    assertEquals("https://api.openai.com/v1", query["resource"])
    assertEquals(request.state, query["state"])
    assertEquals(request.nonce, query["nonce"])
    assertEquals(request.hostId, query["ext_agent_host_id"])
    assertEquals("S256", query["code_challenge_method"])
    assertEquals(AuthorizationRequest.s256(request.codeVerifier), query["code_challenge"])
    assertFalse("verifier は URL に載せない", url.contains(request.codeVerifier))
  }

  @Test
  fun `認可ごとに値を作り直す`() {
    val first = AuthorizationRequest.create()
    val second = AuthorizationRequest.create()

    assertNotEquals(first.codeVerifier, second.codeVerifier)
    assertNotEquals(first.state, second.state)
    assertNotEquals(first.nonce, second.nonce)
    assertNotEquals(first.hostId, second.hostId)
    assertTrue(first.codeVerifier.length in 43..128)
    assertTrue(first.hostId.startsWith("urn:uuid:"))
  }

  @Test
  fun `toString に秘密の値を出さない`() {
    val request = AuthorizationRequest.create()
    assertFalse(request.toString().contains(request.codeVerifier))
    assertFalse(request.toString().contains(request.state))
  }
}
