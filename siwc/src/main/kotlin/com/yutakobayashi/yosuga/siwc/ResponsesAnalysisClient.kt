package com.yutakobayashi.yosuga.siwc

import com.yutakobayashi.yosuga.data.analysis.AnalysisClientResult
import com.yutakobayashi.yosuga.data.analysis.AnalysisDefaults
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import com.yutakobayashi.yosuga.data.analysis.AnalysisHttp
import com.yutakobayashi.yosuga.data.analysis.AnalysisHttp.singleAttempt
import com.yutakobayashi.yosuga.data.analysis.AnalysisImage
import android.util.Log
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
 *
 * 受け付けられなかった項目（`error.param`）は [diagnostics] に渡す。既定ではログに出す。
 */
class ResponsesAnalysisClient(
  baseClient: OkHttpClient = OkHttpClient(),
  private val endpoint: HttpUrl = Siwc.RESPONSES_URL.toHttpUrl(),
  connectTimeoutMillis: Long = AnalysisDefaults.CONNECT_TIMEOUT_MILLIS,
  callTimeoutMillis: Long = AnalysisDefaults.CALL_TIMEOUT_MILLIS,
  private val diagnostics: ResponsesDiagnostics = LogDiagnostics,
) {
  private val client = AnalysisHttp.client(baseClient, connectTimeoutMillis, callTimeoutMillis)

  suspend fun analyze(accessToken: String, model: String, images: List<AnalysisImage>): AnalysisClientResult {
    val request =
      Request.Builder()
        .url(endpoint)
        .header("Authorization", "Bearer $accessToken")
        .header("Accept", "text/event-stream")
        .singleAttempt()
        .post(ResponsesProtocol.requestBody(model, images).toRequestBody(AnalysisHttp.JSON))
        .build()
    return AnalysisHttp.execute(client.newCall(request), ::interpret)
  }

  private fun interpret(response: Response): AnalysisClientResult {
    val body = response.body ?: return AnalysisClientResult.Failed(AnalysisFailure.InvalidResponse)
    if (response.isSuccessful) return ResponsesProtocol.readStream(body.source(), diagnostics)
    return AnalysisClientResult.Failed(ResponsesProtocol.errorResponseFailure(response.code, body.string(), diagnostics))
  }

  private object LogDiagnostics : ResponsesDiagnostics {
    override fun unsupportedCapability(param: String?) {
      Log.w(TAG, "subscription_sharing_unsupported_capability: param=$param")
    }
  }

  private companion object {
    const val TAG = "SiwcResponses"
  }
}
