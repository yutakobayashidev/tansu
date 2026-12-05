package com.yutakobayashi.yosuga.siwc

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** サインアウトで、リフレッシュトークンを revocation エンドポイントで無効にしてから端末のトークンを消す。 */
class SiwcSignOutTest {
  private val server = MockWebServer()
  private val store = InMemorySiwcCredentialStore()
  /** revocation エンドポイントが順に返す応答。尽きたら空の 200。 */
  private val revocationResponses = ArrayDeque<MockResponse>()
  private var discoveryResponse: (() -> MockResponse)? = null
  private val sleeps = mutableListOf<Long>()

  @Before
  fun setUp() {
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse =
          when (request.path) {
            DISCOVERY_PATH -> discoveryResponse?.invoke() ?: discovery()
            REVOCATION_PATH -> synchronized(revocationResponses) { revocationResponses.removeFirstOrNull() } ?: MockResponse()
            else -> MockResponse().setResponseCode(404)
          }
      }
    server.start()
    store.stored = signedIn()
  }

  @After
  fun tearDown() {
    server.shutdown()
  }

  private fun session() =
    SiwcSession(
      store = store,
      endpoints =
        SiwcEndpoints(
          authorizeUrl = "https://auth.invalid/authorize",
          tokenUrl = "https://auth.invalid/token",
          discoveryUrl = server.url(DISCOVERY_PATH).toString(),
        ),
      revocationClient = SiwcRevocationClient(server.url(DISCOVERY_PATH).toString(), timeoutMillis = 2_000),
      sleep = { sleeps += it },
    )

  private fun discovery() =
    MockResponse()
      .setBody("""{"issuer":"${TestIdTokens.ISSUER}","revocation_endpoint":"${server.url(REVOCATION_PATH)}"}""")

  private fun enqueueRevocation(vararg responses: MockResponse) {
    synchronized(revocationResponses) { revocationResponses.addAll(responses) }
  }

  /** 受けたリクエストのうち、revocation エンドポイントへのもの。 */
  private fun revocationRequests(): List<RecordedRequest> =
    generateSequence { server.takeRequest(0, TimeUnit.SECONDS) }.filter { it.path == REVOCATION_PATH }.toList()

  @Test
  fun `200 なら revoke できたとして、端末のトークンを消す`() = runBlocking {
    val session = session()

    val result = session.signOut()

    assertEquals(SiwcSignOutResult.SignedOut, result)
    val request = revocationRequests().single()
    assertEquals("POST", request.method)
    assertEquals("application/x-www-form-urlencoded", request.getHeader("Content-Type"))
    assertEquals(
      mapOf("token" to "refresh-0", "token_type_hint" to "refresh_token", "client_id" to CLIENT_ID),
      LoopbackCallbackServer.parseQuery(request.body.readUtf8()),
    )
    assertSignedOutKeepingRegistration(session)
    assertEquals(emptyList<Long>(), sleeps)
  }

  @Test
  fun `5xx が続いたら間隔を空けて再試行し、200 が返れば revoke できたとする`() = runBlocking {
    enqueueRevocation(MockResponse().setResponseCode(503), MockResponse().setResponseCode(502), MockResponse())
    val session = session()

    val result = session.signOut()

    assertEquals(SiwcSignOutResult.SignedOut, result)
    assertEquals(3, revocationRequests().size)
    assertEquals(SiwcSession.DEFAULT_REVOCATION_RETRY_DELAYS_MILLIS, sleeps)
    assertSignedOutKeepingRegistration(session)
  }

  @Test
  fun `5xx が上限まで続いたら、端末のトークンは消して確認できなかったと返す`() = runBlocking {
    enqueueRevocation(*Array(5) { MockResponse().setResponseCode(500) })
    val session = session()

    val result = session.signOut()

    assertEquals(SiwcSignOutResult.RevocationUnconfirmed, result)
    // 最初の 1 回と、再試行の間隔の数だけ送る。
    assertEquals(1 + SiwcSession.DEFAULT_REVOCATION_RETRY_DELAYS_MILLIS.size, revocationRequests().size)
    assertEquals(SiwcSession.DEFAULT_REVOCATION_RETRY_DELAYS_MILLIS, sleeps)
    assertSignedOutKeepingRegistration(session)
  }

  @Test
  fun `通信に失敗したら再試行し、最後まで失敗すれば確認できなかったと返す`() = runBlocking {
    enqueueRevocation(*Array(5) { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) })
    val session = session()

    val result = session.signOut()

    assertEquals(SiwcSignOutResult.RevocationUnconfirmed, result)
    assertEquals(1 + SiwcSession.DEFAULT_REVOCATION_RETRY_DELAYS_MILLIS.size, revocationRequests().size)
    assertEquals(SiwcSession.DEFAULT_REVOCATION_RETRY_DELAYS_MILLIS, sleeps)
    assertSignedOutKeepingRegistration(session)
  }

  @Test
  fun `通信に失敗した後の再試行で 200 が返れば revoke できたとする`() = runBlocking {
    enqueueRevocation(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST), MockResponse())
    val session = session()

    assertEquals(SiwcSignOutResult.SignedOut, session.signOut())
    assertEquals(2, revocationRequests().size)
    assertEquals(SiwcSession.DEFAULT_REVOCATION_RETRY_DELAYS_MILLIS.take(1), sleeps)
  }

  @Test
  fun `discovery の 5xx も再試行する`() = runBlocking {
    var discoveryCalls = 0
    discoveryResponse = {
      discoveryCalls += 1
      if (discoveryCalls == 1) MockResponse().setResponseCode(503) else discovery()
    }
    val session = session()

    assertEquals(SiwcSignOutResult.SignedOut, session.signOut())
    assertEquals(1, revocationRequests().size)
    assertEquals(2, discoveryCalls)
  }

  @Test
  fun `4xx は再試行せず、端末のトークンは消して確認できなかったと返す`() = runBlocking {
    enqueueRevocation(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_client"}"""))
    val session = session()

    val result = session.signOut()

    assertEquals(SiwcSignOutResult.RevocationUnconfirmed, result)
    assertEquals(1, revocationRequests().size)
    assertEquals(emptyList<Long>(), sleeps)
    assertSignedOutKeepingRegistration(session)
  }

  @Test
  fun `discovery に revocation_endpoint が無ければ再試行せず、確認できなかったと返す`() = runBlocking {
    discoveryResponse = { MockResponse().setBody("""{"issuer":"${TestIdTokens.ISSUER}"}""") }
    val session = session()

    assertEquals(SiwcSignOutResult.RevocationUnconfirmed, session.signOut())
    assertEquals(0, revocationRequests().size)
    assertEquals(emptyList<Long>(), sleeps)
    assertSignedOutKeepingRegistration(session)
  }

  @Test
  fun `リフレッシュトークンが無ければ revoke せずにトークンを消す`() = runBlocking {
    store.stored = store.stored!!.withRegistration(store.stored!!.selected!!.copy(tokens = null))
    val session = session()

    assertEquals(SiwcSignOutResult.SignedOut, session.signOut())
    assertEquals(0, server.requestCount)
    assertSignedOutKeepingRegistration(session)
  }

  @Test
  fun `保存が無ければ何も送らない`() = runBlocking {
    store.stored = null
    val session = session()

    assertEquals(SiwcSignOutResult.SignedOut, session.signOut())
    assertEquals(0, server.requestCount)
    assertNull(store.stored)
  }

  /** トークンだけを消し、client_id・アカウント・端末の識別子は残している。 */
  private suspend fun assertSignedOutKeepingRegistration(session: SiwcSession) {
    assertEquals(SiwcCredentials(CLIENT_ID, tokens = null, account = ACCOUNT, idToken = null), store.stored!!.selected)
    assertEquals(HOST_ID, store.stored!!.hostId)
    assertEquals(SiwcAuthState.SignedOut, session.state.value)
    assertFalse(session.isSignedIn.value)
    assertEquals(AccessTokenResult.SignedOut, session.accessToken())
  }

  private fun signedIn() =
    SiwcStoredState(
      hostId = HOST_ID,
      registrations =
        listOf(
          SiwcCredentials(
            CLIENT_ID,
            SiwcTokens("access-0", "refresh-0", Long.MAX_VALUE, SCOPE),
            ACCOUNT,
            "stored-id-token",
          )
        ),
      selectedClientId = CLIENT_ID,
    )

  private companion object {
    const val CLIENT_ID = TestIdTokens.CLIENT_ID
    const val HOST_ID = "urn:uuid:00000000-0000-4000-8000-000000000001"
    const val SCOPE = "chatgpt.tokens.use.direct offline_access openid"
    const val DISCOVERY_PATH = TestIdTokens.DISCOVERY_PATH
    const val REVOCATION_PATH = TestIdTokens.REVOCATION_PATH
    val ACCOUNT = SiwcAccount(TestIdTokens.ISSUER, TestIdTokens.SUBJECT, TestIdTokens.EMAIL)
  }
}
