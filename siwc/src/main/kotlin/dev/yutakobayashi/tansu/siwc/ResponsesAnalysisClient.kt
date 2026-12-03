package dev.yutakobayashi.tansu.siwc

import dev.yutakobayashi.tansu.data.analysis.AnalysisClientResult
import dev.yutakobayashi.tansu.data.analysis.AnalysisDefaults
import dev.yutakobayashi.tansu.data.analysis.AnalysisFailure
import dev.yutakobayashi.tansu.data.analysis.AnalysisHttp
import dev.yutakobayashi.tansu.data.analysis.AnalysisHttp.singleAttempt
import dev.yutakobayashi.tansu.data.analysis.AnalysisImage
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Responses API（`POST /v1/responses`）で名刺画像を解析する。SIWC が使う。
 *
 * `store: false`・`stream: true` で送り、SSE のイベントから本文を読む。1 回の呼び出しで HTTP リクエストを
 * 1 回だけ送る。自動リトライはせず、リダイレクトにも従わない（[AnalysisHttp]）。
 */
class ResponsesAnalysisClient(
  baseClient: OkHttpClient = OkHttpClient(),
  private val endpoint: HttpUrl = Siwc.RESPONSES_URL.toHttpUrl(),
  connectTimeoutMillis: Long = AnalysisDefaults.CONNECT_TIMEOUT_MILLIS,
  callTimeoutMillis: Long = AnalysisDefaults.CALL_TIMEOUT_MILLIS,
) {
  private val client = AnalysisHttp.client(baseClient, connectTimeoutMillis, callTimeoutMillis)

  suspend fun analyze(accessToken: String, model: String, image: AnalysisImage): AnalysisClientResult {
    val request =
      Request.Builder()
        .url(endpoint)
        .header("Authorization", "Bearer $accessToken")
        .header("Accept", "text/event-stream")
        .singleAttempt()
        .post(ResponsesProtocol.requestBody(model, image).toRequestBody(AnalysisHttp.JSON))
        .build()
    return AnalysisHttp.execute(client.newCall(request), ::interpret)
  }

  private fun interpret(response: Response): AnalysisClientResult {
    val body = response.body ?: return AnalysisClientResult.Failed(AnalysisFailure.InvalidResponse)
    if (response.isSuccessful) return ResponsesProtocol.readStream(body.source())
    val failure =
      ResponsesProtocol.errorCodeFailure(body.string())
        ?: when (response.code) {
          // アクセストークンが失効した（401）か、付与スコープが足りない（403）。どちらも再サインインで直る。
          401,
          403 -> AnalysisFailure.ReauthenticationRequired
          429 -> AnalysisFailure.RateLimited
          else -> AnalysisFailure.InvalidResponse
        }
    return AnalysisClientResult.Failed(failure)
  }
}
