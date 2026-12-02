package dev.yutakobayashi.tansu.siwc

import dev.yutakobayashi.tansu.data.analysis.AnalysisClientResult
import dev.yutakobayashi.tansu.data.analysis.AnalysisFailure
import dev.yutakobayashi.tansu.data.analysis.AnalysisImage
import dev.yutakobayashi.tansu.testing.AnalysisFixture
import dev.yutakobayashi.tansu.testing.Sse
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** `tansu.siwc=true` のビルドだけで走る。 */
class SiwcAuthMethodTest {
  private val server = MockWebServer()
  private val image = AnalysisImage(byteArrayOf(1, 2, 3), "image/jpeg")

  @Before
  fun setUp() {
    server.start()
  }

  @After
  fun tearDown() {
    server.shutdown()
  }

  /** 呼ばれるたびに次のトークンを返す。期限切れのたびに更新される状況を表す。 */
  private class RotatingSession(private val signedIn: Boolean, private val tokens: ArrayDeque<String?>) : SiwcSession {
    var refreshes = 0

    override suspend fun isSignedIn(): Boolean = signedIn

    override suspend fun freshAccessToken(): String? {
      refreshes += 1
      return tokens.removeFirstOrNull()
    }
  }

  private fun method(session: SiwcSession) =
    SiwcAuthMethod(
      session,
      model = { "model-fixture" },
      client = ResponsesAnalysisClient(endpoint = server.url("/v1/responses"), connectTimeoutMillis = 2_000, callTimeoutMillis = 2_000),
    )

  @Test
  fun `サインインしていなければ解析クライアントを返さない`() = runTest {
    assertNull(method(SiwcSession.SignedOut).analysisClient())
  }

  @Test
  fun `送信の直前にトークンを受け取り、解析ごとに更新後の値を送る`() = runTest {
    val session = RotatingSession(signedIn = true, tokens = ArrayDeque(listOf("token-1", "token-2")))
    val client = method(session).analysisClient()!!
    assertEquals(0, session.refreshes)
    server.enqueue(Sse.response(Sse.responsesEvents(AnalysisFixture.NoCard.content)))
    server.enqueue(Sse.response(Sse.responsesEvents(AnalysisFixture.JapaneseSingle.content)))

    assertEquals(AnalysisFixture.NoCard.result, client.analyze(image))
    assertEquals(AnalysisFixture.JapaneseSingle.result, client.analyze(image))

    val first = server.takeRequest()
    val second = server.takeRequest()
    assertEquals("Bearer token-1", first.getHeader("Authorization"))
    assertEquals("Bearer token-2", second.getHeader("Authorization"))
    assertEquals("model-fixture", Json.parseToJsonElement(first.body.readUtf8()).jsonObject["model"]!!.jsonPrimitive.content)
    assertEquals(2, session.refreshes)
  }

  @Test
  fun `トークンを更新できなければ送らずに認証の失敗にする`() = runTest {
    val session = RotatingSession(signedIn = true, tokens = ArrayDeque(listOf(null)))

    val result = method(session).analysisClient()!!.analyze(image)

    assertEquals(AnalysisClientResult.Failed(AnalysisFailure.Authentication), result)
    assertEquals(0, server.requestCount)
  }
}
