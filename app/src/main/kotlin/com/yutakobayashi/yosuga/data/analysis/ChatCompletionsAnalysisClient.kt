package com.yutakobayashi.yosuga.data.analysis

import com.yutakobayashi.yosuga.data.analysis.AnalysisHttp.singleAttempt
import com.yutakobayashi.yosuga.data.settings.AnalysisCredentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * OpenAI 互換 API の `POST {baseUrl}/chat/completions` で名刺画像を解析する。BYO が使う。
 *
 * 1 回の呼び出しで HTTP リクエストを 1 回だけ送る。自動リトライはせず、リダイレクトにも従わない
 * （[AnalysisHttp]）。資格情報は呼び出しごとに受け取り、[com.yutakobayashi.yosuga.data.auth.ByoAuthMethod] が
 * 束ねて [AnalysisClient] にする。
 */
class ChatCompletionsAnalysisClient(
  baseClient: OkHttpClient = OkHttpClient(),
  connectTimeoutMillis: Long = AnalysisDefaults.CONNECT_TIMEOUT_MILLIS,
  callTimeoutMillis: Long = AnalysisDefaults.CALL_TIMEOUT_MILLIS,
) {
  private val client = AnalysisHttp.client(baseClient, connectTimeoutMillis, callTimeoutMillis)

  suspend fun analyze(credentials: AnalysisCredentials, images: List<AnalysisImage>): AnalysisClientResult {
    val request =
      Request.Builder()
        .url("${credentials.baseUrl}/chat/completions")
        .header("Authorization", "Bearer ${credentials.apiKey}")
        .header("Accept", "application/json")
        .singleAttempt()
        .post(ChatCompletionsProtocol.requestBody(credentials.model, images).toRequestBody(AnalysisHttp.JSON))
        .build()
    return AnalysisHttp.execute(client.newCall(request), ::interpret)
  }

  private fun interpret(response: Response): AnalysisClientResult =
    when (response.code) {
      in 200..299 ->
        ChatCompletionsProtocol.parseResponse(response.body?.string().orEmpty())
          ?.let { AnalysisClientResult.Read(it) }
          ?: AnalysisClientResult.Failed(AnalysisFailure.InvalidResponse)
      401,
      403 -> AnalysisClientResult.Failed(AnalysisFailure.Authentication)
      429 -> AnalysisClientResult.Failed(AnalysisFailure.RateLimited)
      else -> AnalysisClientResult.Failed(AnalysisFailure.InvalidResponse)
    }
}
