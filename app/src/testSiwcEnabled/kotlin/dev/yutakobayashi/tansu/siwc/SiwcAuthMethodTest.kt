package dev.yutakobayashi.tansu.siwc

import dev.yutakobayashi.tansu.R
import dev.yutakobayashi.tansu.data.analysis.AnalysisClientResult
import dev.yutakobayashi.tansu.data.analysis.AnalysisFailure
import dev.yutakobayashi.tansu.data.analysis.AnalysisImage
import dev.yutakobayashi.tansu.testing.AnalysisFixture
import dev.yutakobayashi.tansu.testing.Sse
import dev.yutakobayashi.tansu.ui.review.Failure
import dev.yutakobayashi.tansu.ui.review.FailureGuidance
import dev.yutakobayashi.tansu.ui.review.guidance
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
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

  private val rejected = mutableListOf<String>()

  private fun method(state: SiwcAuthState, tokens: RotatingTokens = RotatingTokens(ArrayDeque())) =
    SiwcAuthMethod(
      isReady = MutableStateFlow(state == SiwcAuthState.SignedIn),
      accessToken = { tokens.next() },
      model = { "model-fixture" },
      client = ResponsesAnalysisClient(endpoint = server.url("/v1/responses"), connectTimeoutMillis = 2_000, callTimeoutMillis = 2_000),
      rejectAccessToken = { rejected += it },
    )

  private fun signedIn(token: String = "token-1") =
    method(SiwcAuthState.SignedIn, RotatingTokens(ArrayDeque(listOf(AccessTokenResult.Available(token)))))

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
        AccessTokenResult.ReauthRequired to AnalysisFailure.ReauthenticationRequired,
        AccessTokenResult.SignedOut to AnalysisFailure.ReauthenticationRequired,
        AccessTokenResult.TemporarilyUnavailable to AnalysisFailure.Network,
      )
    for ((token, failure) in cases) {
      val result = method(SiwcAuthState.SignedIn, RotatingTokens(ArrayDeque(listOf(token)))).analysisClient()!!.analyze(image)

      assertEquals(AnalysisClientResult.Failed(failure), result)
    }
    assertEquals(0, server.requestCount)
  }

  @Test
  fun `接続先がトークンを拒否したら再サインインを求め、送り直さない`() = runTest {
    for (code in listOf(401, 403)) {
      rejected.clear()
      server.enqueue(MockResponse().setResponseCode(code))

      val result = signedIn("token-$code").analysisClient()!!.analyze(image)

      assertEquals(AnalysisClientResult.Failed(AnalysisFailure.ReauthenticationRequired), result)
      assertEquals(listOf("token-$code"), rejected)
    }
    assertEquals(2, server.requestCount)
  }

  @Test
  fun `利用上限とプラン未有効ではトークンを捨てない`() = runTest {
    server.enqueue(MockResponse().setResponseCode(429).setBody(errorBody(USAGE_LIMIT_EXCEEDED)))
    server.enqueue(MockResponse().setResponseCode(403).setBody(errorBody(USAGE_UNAVAILABLE)))

    assertEquals(AnalysisClientResult.Failed(AnalysisFailure.UsageLimitReached), signedIn().analysisClient()!!.analyze(image))
    assertEquals(AnalysisClientResult.Failed(AnalysisFailure.PlanUnavailable), signedIn().analysisClient()!!.analyze(image))
    assertEquals(emptyList<String>(), rejected)
  }

  @Test
  fun `SIWC の失敗ごとに、次の行動を示す案内を出す`() = runTest {
    // AC25。接続先の応答から、レビュー画面の案内まで通して確かめる。
    val cases =
      listOf(
        MockResponse().setResponseCode(429).setBody(errorBody(USAGE_LIMIT_EXCEEDED)) to R.string.review_failed_usage_limit,
        MockResponse().setResponseCode(403).setBody(errorBody(USAGE_UNAVAILABLE)) to R.string.review_failed_plan_unavailable,
        MockResponse().setResponseCode(401) to R.string.review_failed_reauthentication,
      )
    for ((response, message) in cases) {
      server.enqueue(response)

      val result = signedIn().analysisClient()!!.analyze(image)

      val failure = (result as AnalysisClientResult.Failed).failure
      assertEquals(FailureGuidance(message, opensSettings = true), Failure.Analysis(failure).guidance())
    }
    // トークンを更新できなかったときは、送らずに再サインインを案内する。
    val refreshFailed =
      method(SiwcAuthState.SignedIn, RotatingTokens(ArrayDeque(listOf(AccessTokenResult.ReauthRequired))))
        .analysisClient()!!
        .analyze(image) as AnalysisClientResult.Failed
    assertEquals(
      FailureGuidance(R.string.review_failed_reauthentication, opensSettings = true),
      Failure.Analysis(refreshFailed.failure).guidance(),
    )
    // どの失敗でも自動では送り直さない。
    assertEquals(cases.size, server.requestCount)
  }

  private fun errorBody(code: String) = """{"error":{"code":"$code","message":"x"}}"""

  private companion object {
    const val USAGE_LIMIT_EXCEEDED = "subscription_sharing_usage_limit_exceeded"
    const val USAGE_UNAVAILABLE = "subscription_sharing_usage_unavailable"
  }
}
