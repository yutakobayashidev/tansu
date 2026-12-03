package dev.yutakobayashi.tansu.siwc

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SiwcSessionTest {
  private val tokenServer = MockWebServer()
  private val store = InMemorySiwcCredentialStore()
  private var now = 1_000_000L

  @Before
  fun setUp() {
    tokenServer.start()
  }

  @After
  fun tearDown() {
    tokenServer.shutdown()
  }

  private fun session(): SiwcSession {
    val endpoints =
      SiwcEndpoints(authorizeUrl = "https://auth.invalid/authorize", tokenUrl = tokenServer.url("/token").toString())
    return SiwcSession(
      store = store,
      tokenClient = SiwcTokenClient(endpoints),
      endpoints = endpoints,
      clock = { now },
      callbackTimeoutMillis = 5_000,
    )
  }

  private fun approved(clientId: String? = ISSUED_CLIENT_ID, scope: String = GRANTED_SCOPE) =
    browserRedirectingWith { query ->
      buildMap {
        put("code", "auth-code")
        put("state", query.getValue("state"))
        put("scope", scope)
        clientId?.let { put("client_id", it) }
      }
    }

  private fun tokenJson(
    access: String = "access-1",
    refresh: String? = "refresh-1",
    scope: String? = GRANTED_SCOPE,
    expiresIn: Long = 3600,
  ) = buildString {
    append("""{"token_type":"Bearer","access_token":"$access","expires_in":$expiresIn""")
    refresh?.let { append(""","refresh_token":"$it"""") }
    scope?.let { append(""","scope":"$it"""") }
    append("}")
  }

  @Test
  fun `承認されたら発行済みの client_id でコードを交換し、トークンを保存する`() = runBlocking {
    tokenServer.enqueue(MockResponse().setBody(tokenJson()))
    val session = session()

    val result = session.signIn(approved())

    assertEquals(SiwcSignInResult.Success, result)
    assertEquals(SiwcAuthState.SignedIn, session.state.value)
    assertTrue(session.isSignedIn.value)
    val form = formOf(tokenServer.takeRequest().body.readUtf8())
    assertEquals("authorization_code", form["grant_type"])
    assertEquals(ISSUED_CLIENT_ID, form["client_id"])
    assertEquals("auth-code", form["code"])
    assertTrue(form.getValue("code_verifier").length >= 43)
    assertTrue(form.getValue("redirect_uri").matches(Regex("""http://127\.0\.0\.1:\d+/auth/callback""")))
    assertEquals("https://api.openai.com/v1", form["resource"])
    val stored = store.stored!!
    assertEquals(ISSUED_CLIENT_ID, stored.clientId)
    assertEquals(SiwcTokens("access-1", "refresh-1", now + 3_600_000, GRANTED_SCOPE), stored.tokens)
  }

  @Test
  fun `state が一致しなければ交換せずに失敗する`() = runBlocking {
    val session = session()

    val result =
      session.signIn(
        browserRedirectingWith { mapOf("code" to "auth-code", "state" to "forged", "client_id" to ISSUED_CLIENT_ID) }
      )

    assertEquals(SiwcSignInResult.Failure(SiwcSignInError.StateMismatch), result)
    assertEquals(0, tokenServer.requestCount)
    assertNull(store.stored)
    assertEquals(SiwcAuthState.SignedOut, session.state.value)
  }

  @Test
  fun `invalid_grant は失敗として扱い、何も保存しない`() = runBlocking {
    tokenServer.enqueue(
      MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant","error_description":"bad code"}""")
    )
    val session = session()

    val result = session.signIn(approved())

    assertEquals(SiwcSignInResult.Failure(SiwcSignInError.InvalidGrant), result)
    assertNull(store.stored)
    assertEquals(SiwcAuthState.SignedOut, session.state.value)
  }

  @Test
  fun `付与スコープに chatgpt_tokens_use_direct が無ければ、サインインは残してプランを使わない状態にする`() = runBlocking {
    val partial = "openid profile email offline_access"
    tokenServer.enqueue(MockResponse().setBody(tokenJson(scope = partial)))
    val session = session()

    val result = session.signIn(approved(scope = partial))

    assertEquals(SiwcSignInResult.PlanUsageDeclined, result)
    assertEquals(SiwcAuthState.PlanUsageDisabled, session.state.value)
    assertFalse(session.isSignedIn.value)
    assertEquals(SiwcTokens("access-1", "refresh-1", now + 3_600_000, partial), store.stored!!.tokens)
    // 保存したトークンはプランの利用に使わない。
    assertEquals(AccessTokenResult.PlanUsageDisabled, session.accessToken())
    // プロセスを作り直しても同じ状態から始まる。
    assertEquals(SiwcAuthState.PlanUsageDisabled, session().state.value)
  }

  @Test
  fun `トークン応答に scope が無ければコールバックの scope で判定する`() = runBlocking {
    tokenServer.enqueue(MockResponse().setBody(tokenJson(scope = null)))

    val result = session().signIn(approved(scope = "openid profile"))

    assertEquals(SiwcSignInResult.PlanUsageDeclined, result)
    assertEquals("openid profile", store.stored!!.tokens!!.scope)
  }

  @Test
  fun `同意を断られたら失敗にせず、プランを使わない状態にする`() = runBlocking {
    val session = session()

    val result =
      session.signIn(browserRedirectingWith { mapOf("error" to "access_denied", "state" to it.getValue("state")) })

    assertEquals(SiwcSignInResult.PlanUsageDeclined, result)
    assertEquals(SiwcAuthState.PlanUsageDisabled, session.state.value)
    assertFalse(session.isSignedIn.value)
    assertEquals(0, tokenServer.requestCount)
  }

  @Test
  fun `access_denied 以外の error は失敗にする`() = runBlocking {
    val session = session()

    val result =
      session.signIn(browserRedirectingWith { mapOf("error" to "server_error", "state" to it.getValue("state")) })

    assertEquals(SiwcSignInResult.Failure(SiwcSignInError.AuthorizationFailed("server_error")), result)
    assertEquals(SiwcAuthState.SignedOut, session.state.value)
    assertEquals(0, tokenServer.requestCount)
  }

  @Test
  fun `もう一度許可するときは保存済みの client_id と prompt=consent ですべてのスコープを求める`() = runBlocking {
    store.stored = SiwcCredentials(ISSUED_CLIENT_ID, SiwcTokens("access-0", "refresh-0", now + 3_600_000, "openid"))
    tokenServer.enqueue(MockResponse().setBody(tokenJson()))
    val session = session()
    assertEquals(SiwcAuthState.PlanUsageDisabled, session.state.value)
    var authorizeQuery: Map<String, String> = emptyMap()

    val result =
      session.signIn(
        browserRedirectingWith { query ->
          authorizeQuery = query
          mapOf("code" to "auth-code", "state" to query.getValue("state"), "scope" to GRANTED_SCOPE)
        }
      )

    assertEquals(SiwcSignInResult.Success, result)
    assertEquals(SiwcAuthState.SignedIn, session.state.value)
    assertEquals(ISSUED_CLIENT_ID, authorizeQuery["client_id"])
    assertEquals("consent", authorizeQuery["prompt"])
    assertEquals(Siwc.SCOPES.joinToString(" "), authorizeQuery["scope"])
  }

  @Test
  fun `通常のサインインでは同意画面を強制しない`() = runBlocking {
    tokenServer.enqueue(MockResponse().setBody(tokenJson()))
    var authorizeQuery: Map<String, String> = emptyMap()

    session().signIn(
      browserRedirectingWith { query ->
        authorizeQuery = query
        mapOf("code" to "auth-code", "state" to query.getValue("state"), "client_id" to ISSUED_CLIENT_ID)
      }
    )

    assertEquals(Siwc.DYNAMIC_CLIENT_ID, authorizeQuery["client_id"])
    assertFalse("prompt" in authorizeQuery)
  }

  @Test
  fun `client_id が返らず保存も無ければ失敗し、dynamic_agent_client を使わない`() = runBlocking {
    val result = session().signIn(approved(clientId = null))

    assertEquals(SiwcSignInResult.Failure(SiwcSignInError.MissingClientId), result)
    assertEquals(0, tokenServer.requestCount)
  }

  @Test
  fun `再サインインで client_id が返らなければ保存済みの値を使う`() = runBlocking {
    store.stored = SiwcCredentials(ISSUED_CLIENT_ID, tokens = null)
    tokenServer.enqueue(MockResponse().setBody(tokenJson()))
    val session = session()
    assertEquals(SiwcAuthState.ReauthRequired, session.state.value)

    val result = session.signIn(approved(clientId = null))

    assertEquals(SiwcSignInResult.Success, result)
    assertEquals(ISSUED_CLIENT_ID, formOf(tokenServer.takeRequest().body.readUtf8())["client_id"])
    assertEquals(SiwcAuthState.SignedIn, session.state.value)
  }

  @Test
  fun `ブラウザを開けなければ失敗し、状態を戻す`() = runBlocking {
    val session = session()

    val result = session.signIn({ false })

    assertEquals(SiwcSignInResult.Failure(SiwcSignInError.BrowserUnavailable), result)
    assertEquals(SiwcAuthState.SignedOut, session.state.value)
  }

  @Test
  fun `期限内のアクセストークンは更新せずに返す`() = runBlocking {
    store.stored = signedIn(expiresAt = now + SiwcSession.REFRESH_MARGIN_MILLIS + 1)

    val result = session().accessToken()

    assertEquals("access-0", (result as AccessTokenResult.Available).accessToken)
    assertEquals(0, tokenServer.requestCount)
  }

  @Test
  fun `期限が近ければ更新し、新しいトークンを保存する`() = runBlocking {
    store.stored = signedIn(expiresAt = now + SiwcSession.REFRESH_MARGIN_MILLIS)
    tokenServer.enqueue(MockResponse().setBody(tokenJson(access = "access-2", refresh = null, scope = null)))

    val result = session().accessToken()

    assertEquals("access-2", (result as AccessTokenResult.Available).accessToken)
    val form = formOf(tokenServer.takeRequest().body.readUtf8())
    assertEquals("refresh_token", form["grant_type"])
    assertEquals(ISSUED_CLIENT_ID, form["client_id"])
    assertEquals("refresh-0", form["refresh_token"])
    // 応答に refresh_token と scope が無ければ手元の値を残す。
    assertEquals(SiwcTokens("access-2", "refresh-0", now + 3_600_000, GRANTED_SCOPE), store.stored!!.tokens)
  }

  @Test
  fun `更新が invalid_grant で拒否されたら再サインインを促す状態にする`() = runBlocking {
    store.stored = signedIn(expiresAt = now - 1)
    tokenServer.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
    val session = session()

    val result = session.accessToken()

    assertEquals(AccessTokenResult.ReauthRequired, result)
    assertEquals(SiwcAuthState.ReauthRequired, session.state.value)
    assertFalse(session.isSignedIn.value)
    assertNull(store.stored!!.tokens)
    assertEquals(ISSUED_CLIENT_ID, store.stored!!.clientId)
    assertEquals(AccessTokenResult.ReauthRequired, session.accessToken())
    assertEquals(1, tokenServer.requestCount)
  }

  @Test
  fun `接続先が拒否したトークンを捨てて再サインインを促し、client_id は残す`() = runBlocking {
    store.stored = signedIn(expiresAt = now + SiwcSession.REFRESH_MARGIN_MILLIS + 1)
    val session = session()

    session.rejectAccessToken("access-0")

    assertEquals(SiwcAuthState.ReauthRequired, session.state.value)
    assertNull(store.stored!!.tokens)
    assertEquals(ISSUED_CLIENT_ID, store.stored!!.clientId)
    assertEquals(0, tokenServer.requestCount)
  }

  @Test
  fun `拒否されたトークンが既に置き換わっていれば何もしない`() = runBlocking {
    val current = signedIn(expiresAt = now + SiwcSession.REFRESH_MARGIN_MILLIS + 1)
    store.stored = current
    val session = session()

    session.rejectAccessToken("access-old")

    assertEquals(SiwcAuthState.SignedIn, session.state.value)
    assertEquals(current, store.stored)
  }

  @Test
  fun `更新でスコープが外れたら、トークンは残してプランを使わない状態にする`() = runBlocking {
    store.stored = signedIn(expiresAt = now - 1)
    tokenServer.enqueue(MockResponse().setBody(tokenJson(scope = "openid")))
    val session = session()

    assertEquals(AccessTokenResult.PlanUsageDisabled, session.accessToken())
    assertEquals("openid", store.stored!!.tokens!!.scope)
    assertEquals(SiwcAuthState.PlanUsageDisabled, session.state.value)
  }

  @Test
  fun `更新がサーバーエラーなら保存済みのトークンを残す`() = runBlocking {
    val before = signedIn(expiresAt = now - 1)
    store.stored = before
    tokenServer.enqueue(MockResponse().setResponseCode(503))
    val session = session()

    assertEquals(AccessTokenResult.TemporarilyUnavailable, session.accessToken())
    assertEquals(before, store.stored)
    assertEquals(SiwcAuthState.SignedIn, session.state.value)
  }

  @Test
  fun `forceRefresh なら期限内でも更新する`() = runBlocking {
    store.stored = signedIn(expiresAt = now + 3_600_000)
    tokenServer.enqueue(MockResponse().setBody(tokenJson(access = "access-2")))

    val result = session().accessToken(forceRefresh = true)

    assertEquals("access-2", (result as AccessTokenResult.Available).accessToken)
    assertEquals("refresh-1", store.stored!!.tokens!!.refreshToken)
  }

  @Test
  fun `サインアウトでトークンと client_id を消す`() = runBlocking {
    store.stored = signedIn(expiresAt = now + 3_600_000)
    val session = session()
    assertTrue(session.isSignedIn.value)

    session.signOut()

    assertNull(store.stored)
    assertEquals(SiwcAuthState.SignedOut, session.state.value)
    assertFalse(session.isSignedIn.value)
    assertEquals(AccessTokenResult.SignedOut, session.accessToken())
  }

  @Test
  fun `toString にトークンと client_id を出さない`() {
    val text = signedIn(expiresAt = 0).toString() + AccessTokenResult.Available("access-0")
    assertFalse(text.contains("access-0"))
    assertFalse(text.contains("refresh-0"))
    assertFalse(text.contains(ISSUED_CLIENT_ID))
  }

  private fun signedIn(expiresAt: Long) =
    SiwcCredentials(ISSUED_CLIENT_ID, SiwcTokens("access-0", "refresh-0", expiresAt, GRANTED_SCOPE))

  private fun formOf(body: String) = LoopbackCallbackServer.parseQuery(body)

  private companion object {
    const val ISSUED_CLIENT_ID = "oaiapp_test"
    const val GRANTED_SCOPE = "chatgpt.tokens.use.direct email offline_access openid profile resource.invoke"
  }
}
