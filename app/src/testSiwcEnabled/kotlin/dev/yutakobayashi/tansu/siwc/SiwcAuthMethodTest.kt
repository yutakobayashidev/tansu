package dev.yutakobayashi.tansu.siwc

import dev.yutakobayashi.tansu.data.analysis.AnalysisClientResult
import dev.yutakobayashi.tansu.data.analysis.AnalysisFailure
import dev.yutakobayashi.tansu.data.analysis.AnalysisImage
import dev.yutakobayashi.tansu.testing.AnalysisFixture
import dev.yutakobayashi.tansu.testing.Sse
import kotlinx.coroutines.flow.MutableStateFlow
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

  /** 呼ばれるたびに次の結果を返す。期限切れのたびに更新される状況を表す。 */
  private class RotatingTokens(private val results: ArrayDeque<AccessTokenResult>) {
    var calls = 0

    fun next(): AccessTokenResult {
      calls += 1
      return results.removeFirst()
    }
  }

  private fun method(state: SiwcAuthState, tokens: RotatingTokens = RotatingTokens(ArrayDeque())) =
    SiwcAuthMethod(
      isReady = MutableStateFlow(state == SiwcAuthState.SignedIn),
      accessToken = { tokens.next() },
      model = { "model-fixture" },
      client = ResponsesAnalysisClient(endpoint = server.url("/v1/responses"), connectTimeoutMillis = 2_000, callTimeoutMillis = 2_000),
    )

  @Test
  fun `サインインしていなければ解析クライアントを返さない`() = runTest {
    assertNull(SiwcAuthMethod.signedOut().analysisClient())
    assertNull(method(SiwcAuthState.SignedOut).analysisClient())
    assertNull(method(SiwcAuthState.ReauthRequired).analysisClient())
    assertNull(method(SiwcAuthState.SigningIn).analysisClient())
  }

  @Test
  fun `送信の直前にトークンを受け取り、解析ごとに更新後の値を送る`() = runTest {
    val tokens = RotatingTokens(ArrayDeque(listOf(AccessTokenResult.Available("token-1"), AccessTokenResult.Available("token-2"))))
    val client = method(SiwcAuthState.SignedIn, tokens).analysisClient()!!
    assertEquals(0, tokens.calls)
    server.enqueue(Sse.response(Sse.responsesEvents(AnalysisFixture.NoCard.content)))
    server.enqueue(Sse.response(Sse.responsesEvents(AnalysisFixture.JapaneseSingle.content)))

    assertEquals(AnalysisFixture.NoCard.result, client.analyze(image))
    assertEquals(AnalysisFixture.JapaneseSingle.result, client.analyze(image))

    val first = server.takeRequest()
    val second = server.takeRequest()
    assertEquals("Bearer token-1", first.getHeader("Authorization"))
    assertEquals("Bearer token-2", second.getHeader("Authorization"))
    assertEquals("model-fixture", Json.parseToJsonElement(first.body.readUtf8()).jsonObject["model"]!!.jsonPrimitive.content)
    assertEquals(2, tokens.calls)
  }

  @Test
  fun `トークンを得られなければ送らずに失敗にする`() = runTest {
    val cases =
      listOf(
        AccessTokenResult.ReauthRequired to AnalysisFailure.Authentication,
        AccessTokenResult.SignedOut to AnalysisFailure.Authentication,
        AccessTokenResult.TemporarilyUnavailable to AnalysisFailure.Network,
      )
    for ((token, failure) in cases) {
      val result = method(SiwcAuthState.SignedIn, RotatingTokens(ArrayDeque(listOf(token)))).analysisClient()!!.analyze(image)

      assertEquals(AnalysisClientResult.Failed(failure), result)
    }
    assertEquals(0, server.requestCount)
  }
}
