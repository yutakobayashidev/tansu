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
  private val oidcServer = MockWebServer()
  private val idTokens = TestIdTokens()
  private val store = InMemorySiwcCredentialStore()
  private var now = 1_800_000_000_000L

  @Before
  fun setUp() {
    tokenServer.start()
    idTokens.serveOidc(oidcServer)
    oidcServer.start()
  }

  @After
  fun tearDown() {
    tokenServer.shutdown()
    oidcServer.shutdown()
  }

  private fun session(): SiwcSession {
    val endpoints =
      SiwcEndpoints(
        authorizeUrl = "https://auth.invalid/authorize",
        tokenUrl = tokenServer.url("/token").toString(),
        discoveryUrl = oidcServer.url(TestIdTokens.DISCOVERY_PATH).toString(),
      )
    return SiwcSession(
      store = store,
      tokenClient = SiwcTokenClient(endpoints),
      endpoints = endpoints,
      clock = { now },
      callbackTimeoutMillis = 5_000,
    )
  }

  /** 認可 URL の nonce で署名した、検証を通る ID トークン。[overrides] でクレームを変える。 */
  private fun idToken(nonce: String, overrides: Map<String, Any?> = emptyMap()) =
    idTokens.sign(idTokens.claims(nonce, now, overrides))

  /**
   * 利用者が承認したことにする。
   *
   * [tokenBody] が `null` でなければ、認可 URL の nonce を渡して作ったトークン応答を交換の応答として用意する。
   * 交換の前に失敗する場合や、応答を自分で用意する場合は `null` にする。
   */
  private fun approved(
    clientId: String? = ISSUED_CLIENT_ID,
    scope: String = GRANTED_SCOPE,
    tokenBody: ((nonce: String) -> String)? = { nonce -> tokenJson(idToken = idToken(nonce)) },
  ) =
    browserRedirectingWith { query ->
      tokenBody?.let { tokenServer.enqueue(MockResponse().setBody(it(query.getValue("nonce")))) }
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
    idToken: String? = null,
  ) = buildString {
    append("""{"token_type":"Bearer","access_token":"$access","expires_in":$expiresIn""")
    refresh?.let { append(""","refresh_token":"$it"""") }
    idToken?.let { append(""","id_token":"$it"""") }
    scope?.let { append(""","scope":"$it"""") }
    append("}")
  }

  @Test
  fun `承認されたら発行済みの client_id でコードを交換し、ID トークンを検証してから保存する`() = runBlocking {
    var issuedIdToken: String? = null
    val session = session()

    val result =
      session.signIn(approved(tokenBody = { nonce -> tokenJson(idToken = idToken(nonce).also { issuedIdToken = it }) }))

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
    assertEquals(
      SiwcAccount(TestIdTokens.ISSUER, TestIdTokens.SUBJECT, TestIdTokens.EMAIL, issuedIdToken!!),
      stored.account,
    )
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

    val result = session.signIn(approved(tokenBody = null))

    assertEquals(SiwcSignInResult.Failure(SiwcSignInError.InvalidGrant), result)
    assertNull(store.stored)
    assertEquals(SiwcAuthState.SignedOut, session.state.value)
  }

  @Test
  fun `付与スコープに chatgpt_tokens_use_direct が無ければ、サインインは残してプランを使わない状態にする`() = runBlocking {
    val partial = "openid profile email offline_access"
    val session = session()

    val result =
      session.signIn(approved(scope = partial, tokenBody = { tokenJson(scope = partial, idToken = idToken(it)) }))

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
    val result =
      session()
        .signIn(approved(scope = "openid profile", tokenBody = { tokenJson(scope = null, idToken = idToken(it)) }))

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
    val session = session()
    assertEquals(SiwcAuthState.PlanUsageDisabled, session.state.value)
    var authorizeQuery: Map<String, String> = emptyMap()

    val result =
      session.signIn(
        browserRedirectingWith { query ->
          authorizeQuery = query
          tokenServer.enqueue(MockResponse().setBody(tokenJson(idToken = idToken(query.getValue("nonce")))))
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
    var authorizeQuery: Map<String, String> = emptyMap()

    val result =
      session().signIn(
        browserRedirectingWith { query ->
          authorizeQuery = query
          tokenServer.enqueue(MockResponse().setBody(tokenJson(idToken = idToken(query.getValue("nonce")))))
          mapOf("code" to "auth-code", "state" to query.getValue("state"), "client_id" to ISSUED_CLIENT_ID)
        }
      )

    assertEquals(SiwcSignInResult.Success, result)
    assertEquals(Siwc.DYNAMIC_CLIENT_ID, authorizeQuery["client_id"])
    assertFalse("prompt" in authorizeQuery)
  }

  @Test
  fun `client_id が返らず保存も無ければ失敗し、dynamic_agent_client を使わない`() = runBlocking {
    val result = session().signIn(approved(clientId = null, tokenBody = null))

    assertEquals(SiwcSignInResult.Failure(SiwcSignInError.MissingClientId), result)
    assertEquals(0, tokenServer.requestCount)
  }

  @Test
  fun `再サインインで client_id が返らなければ保存済みの値を使う`() = runBlocking {
    store.stored = SiwcCredentials(ISSUED_CLIENT_ID, tokens = null)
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

  /** ID トークンの検証で失敗し、保存済みの資格情報（[before]）を変えないことを確かめる。 */
  private fun assertRejectedWithoutSaving(
    expected: SiwcSignInError,
    before: SiwcCredentials? = null,
    tokenBody: (nonce: String) -> String,
  ) = runBlocking {
    store.stored = before
    val session = session()
    val stateBefore = session.state.value

    val result = session.signIn(approved(tokenBody = tokenBody))

    assertEquals(SiwcSignInResult.Failure(expected), result)
    assertEquals(before, store.stored)
    assertEquals(stateBefore, session.state.value)
    assertEquals(1, tokenServer.requestCount)
  }

  @Test
  fun `ID トークンの署名が不正なら何も保存しない`() {
    val otherKey = TestIdTokens().keyPair
    assertRejectedWithoutSaving(SiwcSignInError.InvalidIdToken(IdTokenRejection.BadSignature)) { nonce ->
      tokenJson(idToken = idTokens.sign(idTokens.claims(nonce, now), signWith = otherKey))
    }
  }

  @Test
  fun `ID トークンの iss が一致しなければ何も保存しない`() {
    assertRejectedWithoutSaving(SiwcSignInError.InvalidIdToken(IdTokenRejection.IssuerMismatch)) { nonce ->
      tokenJson(idToken = idToken(nonce, mapOf("iss" to "https://auth.invalid")))
    }
  }

  @Test
  fun `ID トークンの aud が発行済みの client_id でなければ何も保存しない`() {
    assertRejectedWithoutSaving(SiwcSignInError.InvalidIdToken(IdTokenRejection.AudienceMismatch)) { nonce ->
      tokenJson(idToken = idToken(nonce, mapOf("aud" to Siwc.DYNAMIC_CLIENT_ID)))
    }
  }

  @Test
  fun `ID トークンが期限切れなら何も保存しない`() {
    val nowSeconds = now / 1000
    assertRejectedWithoutSaving(SiwcSignInError.InvalidIdToken(IdTokenRejection.Expired)) { nonce ->
      tokenJson(idToken = idToken(nonce, mapOf("iat" to nowSeconds - 7200, "exp" to nowSeconds - 3600)))
    }
  }

  @Test
  fun `ID トークンの nonce がこの試行の値でなければ何も保存しない`() {
    assertRejectedWithoutSaving(SiwcSignInError.InvalidIdToken(IdTokenRejection.NonceMismatch)) {
      tokenJson(idToken = idToken("nonce-of-another-attempt"))
    }
  }

  @Test
  fun `トークン応答に ID トークンが無ければ何も保存しない`() {
    assertRejectedWithoutSaving(SiwcSignInError.InvalidIdToken(IdTokenRejection.Missing)) { tokenJson() }
  }

  @Test
  fun `ID トークンを検証できなければ保存済みの資格情報も置き換えない`() {
    val before = signedIn(expiresAt = now + 3_600_000)
    assertRejectedWithoutSaving(SiwcSignInError.InvalidIdToken(IdTokenRejection.NonceMismatch), before) {
      tokenJson(idToken = idToken("nonce-of-another-attempt"))
    }
  }

  @Test
  fun `再サインインで sub が保存済みのアカウントと違えば置き換えない`() {
    val before = signedIn(expiresAt = now + 3_600_000)
    assertRejectedWithoutSaving(SiwcSignInError.AccountMismatch, before) { nonce ->
      tokenJson(idToken = idToken(nonce, mapOf("sub" to "another-user")))
    }
  }

  @Test
  fun `再サインインを待つ状態でも sub が違えば置き換えない`() {
    val before = signedIn(expiresAt = 0).copy(tokens = null)
    assertRejectedWithoutSaving(SiwcSignInError.AccountMismatch, before) { nonce ->
      tokenJson(idToken = idToken(nonce, mapOf("sub" to "another-user")))
    }
  }

  @Test
  fun `再サインインで sub が同じなら資格情報と ID トークンを置き換える`() = runBlocking {
    store.stored = signedIn(expiresAt = now + 3_600_000).copy(tokens = null)
    var issuedIdToken: String? = null
    val session = session()

    val result =
      session.signIn(
        approved(tokenBody = { nonce -> tokenJson(access = "access-new", idToken = idToken(nonce).also { issuedIdToken = it }) })
      )

    assertEquals(SiwcSignInResult.Success, result)
    assertEquals("access-new", store.stored!!.tokens!!.accessToken)
    assertEquals(issuedIdToken, store.stored!!.account!!.idToken)
    assertEquals(SiwcAuthState.SignedIn, session.state.value)
  }

  @Test
  fun `サインアウトした後は別のアカウントでサインインできる`() = runBlocking {
    store.stored = signedIn(expiresAt = now + 3_600_000)
    val session = session()
    session.signOut()

    val result = session.signIn(approved(tokenBody = { tokenJson(idToken = idToken(it, mapOf("sub" to "another-user"))) }))

    assertEquals(SiwcSignInResult.Success, result)
    assertEquals("another-user", store.stored!!.account!!.subject)
  }

  @Test
  fun `JWKS を取得できなければ何も保存しない`() = runBlocking {
    oidcServer.dispatcher =
      object : okhttp3.mockwebserver.Dispatcher() {
        override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) =
          MockResponse().setResponseCode(503)
      }
    val session = session()

    val result = session.signIn(approved())

    assertEquals(SiwcSignInResult.Failure(SiwcSignInError.ServerError(503)), result)
    assertNull(store.stored)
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
    // 更新ではアカウントを変えない。
    assertEquals(ACCOUNT, store.stored!!.account)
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
  fun `toString にトークン・client_id・アカウントを出さない`() {
    val text = signedIn(expiresAt = 0).toString() + AccessTokenResult.Available("access-0")
    assertFalse(text.contains("access-0"))
    assertFalse(text.contains("refresh-0"))
    assertFalse(text.contains(ISSUED_CLIENT_ID))
    assertFalse(text.contains(ACCOUNT.subject))
    assertFalse(text.contains(ACCOUNT.email!!))
    assertFalse(text.contains(ACCOUNT.idToken))
  }

  private fun signedIn(expiresAt: Long) =
    SiwcCredentials(ISSUED_CLIENT_ID, SiwcTokens("access-0", "refresh-0", expiresAt, GRANTED_SCOPE), ACCOUNT)

  private fun formOf(body: String) = LoopbackCallbackServer.parseQuery(body)

  private companion object {
    const val ISSUED_CLIENT_ID = TestIdTokens.CLIENT_ID
    val ACCOUNT = SiwcAccount(TestIdTokens.ISSUER, TestIdTokens.SUBJECT, TestIdTokens.EMAIL, "stored-id-token")
    const val GRANTED_SCOPE = "chatgpt.tokens.use.direct email offline_access openid profile resource.invoke"
  }
}
