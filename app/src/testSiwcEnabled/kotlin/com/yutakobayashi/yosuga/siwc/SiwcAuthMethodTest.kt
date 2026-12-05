package com.yutakobayashi.yosuga.siwc

import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.data.analysis.AnalysisClientResult
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import com.yutakobayashi.yosuga.data.analysis.AnalysisImage
import com.yutakobayashi.yosuga.testing.AnalysisFixture
import com.yutakobayashi.yosuga.testing.Sse
import com.yutakobayashi.yosuga.ui.review.Failure
import com.yutakobayashi.yosuga.ui.review.FailureGuidance
import com.yutakobayashi.yosuga.ui.review.guidance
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

/** `yosuga.siwc=true` のビルドだけで走る。 */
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
      client =
        ResponsesAnalysisClient(
          endpoint = server.url("/v1/responses"),
          connectTimeoutMillis = 2_000,
          callTimeoutMillis = 2_000,
          diagnostics = {},
        ),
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
    assertNull(method(SiwcAuthState.PlanUsageDisabled).analysisClient())
  }

  @Test
  fun `送信の直前にトークンを受け取り、解析ごとに更新後の値を送る`() = runTest {
    val tokens = RotatingTokens(ArrayDeque(listOf(AccessTokenResult.Available("token-1"), AccessTokenResult.Available("token-2"))))
    val client = method(SiwcAuthState.SignedIn, tokens).analysisClient()!!
    assertEquals(0, tokens.calls)
    server.enqueue(Sse.response(Sse.responsesEvents(AnalysisFixture.NoCard.content)))
    server.enqueue(Sse.response(Sse.responsesEvents(AnalysisFixture.JapaneseSingle.content)))

    assertEquals(AnalysisFixture.NoCard.result, client.analyze(listOf(image)))
    assertEquals(AnalysisFixture.JapaneseSingle.result, client.analyze(listOf(image)))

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
        AccessTokenResult.PlanUsageDisabled to AnalysisFailure.PlanUsageNotAllowed,
        AccessTokenResult.TemporarilyUnavailable to AnalysisFailure.Network,
      )
    for ((token, failure) in cases) {
      val result = method(SiwcAuthState.SignedIn, RotatingTokens(ArrayDeque(listOf(token)))).analysisClient()!!.analyze(listOf(image))

      assertEquals(AnalysisClientResult.Failed(failure), result)
    }
    assertEquals(0, server.requestCount)
  }

  /**
   * 接続先の応答 1 行分。[response] は呼ぶたびに新しい応答を作る（MockResponse は使い回せない）。
   *
   * @property rejectsToken 保存済みのトークンを捨てて再サインインを求めるか。
   */
  private class Row(
    val name: String,
    val response: () -> MockResponse,
    val failure: AnalysisFailure,
    val guidance: FailureGuidance,
    val rejectsToken: Boolean = false,
  )

  private fun rows(): List<Row> {
    val usageLimit = FailureGuidance(R.string.review_failed_usage_limit, opensUsagePage = true, opensSettings = true)
    val temporarilyUnavailable = FailureGuidance(R.string.review_failed_temporarily_unavailable)
    val notEligible = FailureGuidance(R.string.review_failed_account_not_eligible, opensSettings = true)
    val restricted = FailureGuidance(R.string.review_failed_restricted, opensSettings = true)
    val reauth = FailureGuidance(R.string.review_failed_reauthentication, opensSettings = true)
    val invalid = FailureGuidance(R.string.review_failed_invalid_response)
    fun error(status: Int, code: String) = { MockResponse().setResponseCode(status).setBody(errorBody(code)) }
    fun status(status: Int, body: String = "") = { MockResponse().setResponseCode(status).setBody(body) }
    fun streamFailed(code: String) = { Sse.response(failedStream(code)) }
    return listOf(
      Row("429 利用上限", error(429, USAGE_LIMIT_EXCEEDED), AnalysisFailure.UsageLimitReached, usageLimit),
      Row("503 利用状況を確認できない", error(503, USAGE_UNAVAILABLE), AnalysisFailure.TemporarilyUnavailable, temporarilyUnavailable),
      Row("503 ユーザー情報を確認できない", error(503, USER_UNAVAILABLE), AnalysisFailure.TemporarilyUnavailable, temporarilyUnavailable),
      Row("503 コードなし", status(503, """{"detail":"direct routing unavailable"}"""), AnalysisFailure.TemporarilyUnavailable, temporarilyUnavailable),
      Row("403 対象外のアカウント", error(403, USER_NOT_ELIGIBLE), AnalysisFailure.AccountNotEligible, notEligible),
      Row("403 コードなし（地域のポリシー）", status(403, """{"detail":"region not supported"}"""), AnalysisFailure.Restricted, restricted),
      Row("403 chatpass_v2_scope_not_authorized", error(403, "chatpass_v2_scope_not_authorized"), AnalysisFailure.Restricted, restricted),
      Row("403 chatpass_v2_invalid_authorization_context", error(403, "chatpass_v2_invalid_authorization_context"), AnalysisFailure.Restricted, restricted),
      Row("403 route_not_supported", error(403, "subscription_sharing_route_not_supported"), AnalysisFailure.Restricted, restricted),
      Row("401 コードなし", status(401), AnalysisFailure.ReauthenticationRequired, reauth, rejectsToken = true),
      Row("401 invalid_user", error(401, INVALID_USER), AnalysisFailure.ReauthenticationRequired, reauth, rejectsToken = true),
      Row("400 unsupported_capability", error(400, UNSUPPORTED_CAPABILITY), AnalysisFailure.InvalidResponse, invalid),
      Row("ストリーム途中の利用上限", streamFailed(USAGE_LIMIT_EXCEEDED), AnalysisFailure.UsageLimitReached, usageLimit),
      Row("ストリーム途中の usage_unavailable", streamFailed(USAGE_UNAVAILABLE), AnalysisFailure.TemporarilyUnavailable, temporarilyUnavailable),
      Row("ストリーム途中の user_unavailable", streamFailed(USER_UNAVAILABLE), AnalysisFailure.TemporarilyUnavailable, temporarilyUnavailable),
      Row("ストリーム途中の user_not_eligible", streamFailed(USER_NOT_ELIGIBLE), AnalysisFailure.AccountNotEligible, notEligible),
      Row("ストリーム途中の chatpass_v2", streamFailed("chatpass_v2_scope_not_authorized"), AnalysisFailure.Restricted, restricted),
      Row("ストリーム途中の invalid_user", streamFailed(INVALID_USER), AnalysisFailure.ReauthenticationRequired, reauth, rejectsToken = true),
      Row("ストリーム途中の unsupported_capability", streamFailed(UNSUPPORTED_CAPABILITY), AnalysisFailure.InvalidResponse, invalid),
    )
  }

  @Test
  fun `SIWC の失敗を公式のエラーの意味で分類し、次の行動を示す案内を出す`() = runTest {
    // AC25・#62。接続先の応答から、レビュー画面の案内まで通して確かめる。
    val rows = rows()
    for (row in rows) {
      rejected.clear()
      server.enqueue(row.response())

      val result = signedIn("token-x").analysisClient()!!.analyze(listOf(image))

      val failure = (result as AnalysisClientResult.Failed).failure
      assertEquals(row.name, row.failure, failure)
      assertEquals(row.name, row.guidance, Failure.Analysis(failure).guidance())
      // 再サインインで直るものだけトークンを捨てる。503 や 403 では資格情報を残す。
      assertEquals(row.name, if (row.rejectsToken) listOf("token-x") else emptyList<String>(), rejected)
    }
    // どの失敗でも自動では送り直さない。
    assertEquals(rows.size, server.requestCount)
  }

  @Test
  fun `トークンを更新できなかったときは、送らずに再サインインを案内する`() = runTest {
    val refreshFailed =
      method(SiwcAuthState.SignedIn, RotatingTokens(ArrayDeque(listOf(AccessTokenResult.ReauthRequired))))
        .analysisClient()!!
        .analyze(listOf(image)) as AnalysisClientResult.Failed

    assertEquals(
      FailureGuidance(R.string.review_failed_reauthentication, opensSettings = true),
      Failure.Analysis(refreshFailed.failure).guidance(),
    )
    assertEquals(0, server.requestCount)
  }

  /** 応答が始まってから `response.failed` が届くストリーム（Models and inference §3）。 */
  private fun failedStream(code: String) =
    listOf(
      Sse.Event("""{"type":"response.created","response":{"id":"resp_1","status":"in_progress"}}""", "response.created"),
      Sse.Event(
        """{"type":"response.failed","response":{"id":"resp_1","status":"failed","error":{"code":"$code","message":"x"}}}""",
        "response.failed",
      ),
    )

  private fun errorBody(code: String) = """{"error":{"code":"$code","message":"x"}}"""

  private companion object {
    const val USAGE_LIMIT_EXCEEDED = "subscription_sharing_usage_limit_exceeded"
    const val USAGE_UNAVAILABLE = "subscription_sharing_usage_unavailable"
    const val USER_UNAVAILABLE = "subscription_sharing_user_unavailable"
    const val USER_NOT_ELIGIBLE = "subscription_sharing_user_not_eligible"
    const val INVALID_USER = "subscription_sharing_invalid_user"
    const val UNSUPPORTED_CAPABILITY = "subscription_sharing_unsupported_capability"
  }
}
