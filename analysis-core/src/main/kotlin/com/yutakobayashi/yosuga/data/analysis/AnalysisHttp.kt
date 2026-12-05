package com.yutakobayashi.yosuga.data.analysis

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * 解析リクエストを 1 回だけ送るための HTTP の設定と実行。どの解析クライアントも同じものを使う。
 *
 * 自動リトライはせず、リダイレクトにも従わない。リダイレクトに従うと別ホストへ資格情報を送りうるため、
 * 3xx は各クライアントが応答不正として扱う。
 */
object AnalysisHttp {
  val JSON: MediaType = "application/json".toMediaType()

  fun client(
    baseClient: OkHttpClient,
    connectTimeoutMillis: Long = AnalysisDefaults.CONNECT_TIMEOUT_MILLIS,
    callTimeoutMillis: Long = AnalysisDefaults.CALL_TIMEOUT_MILLIS,
  ): OkHttpClient =
    baseClient
      .newBuilder()
      .retryOnConnectionFailure(false)
      .followRedirects(false)
      .followSslRedirects(false)
      .connectTimeout(connectTimeoutMillis, TimeUnit.MILLISECONDS)
      .readTimeout(callTimeoutMillis, TimeUnit.MILLISECONDS)
      .writeTimeout(callTimeoutMillis, TimeUnit.MILLISECONDS)
      .callTimeout(callTimeoutMillis, TimeUnit.MILLISECONDS)
      .addNetworkInterceptor(SingleAttempt)
      .build()

  /** [client] で作った呼び出しを 1 回だけ送れるようにする。 */
  fun Request.Builder.singleAttempt(): Request.Builder = tag(AttemptCount::class.java, AttemptCount())

  /**
   * [call] を実行し、応答を [interpret] で読む。
   *
   * 接続を張る前の失敗は [AnalysisFailure.NotSent]、リクエストを送り始めたあとの [IOException]
   * （途中切断・タイムアウト）は [AnalysisFailure.Network] にする。コルーチンが中断されたら呼び出しを取り消す。
   *
   * 送り始めたかは [SingleAttempt] が数えた回数で見分ける。ネットワークインターセプターは、接続を張ってから
   * リクエストを書く直前に呼ばれる。一度も呼ばれていなければ、相手には何も届いていない。
   */
  suspend fun execute(call: Call, interpret: (Response) -> AnalysisClientResult): AnalysisClientResult =
    suspendCancellableCoroutine { continuation ->
      continuation.invokeOnCancellation { call.cancel() }
      call.enqueue(
        object : Callback {
          override fun onFailure(call: Call, e: IOException) {
            val attempts = call.request().tag(AttemptCount::class.java)
            // 回数を数えていない呼び出しは、送ったかどうか分からない。送ったものとして扱う。
            val sent = attempts == null || synchronized(attempts) { attempts.value > 0 }
            continuation.resume(
              AnalysisClientResult.Failed(if (sent) AnalysisFailure.Network else AnalysisFailure.NotSent)
            )
          }

          override fun onResponse(call: Call, response: Response) {
            val result =
              try {
                response.use(interpret)
              } catch (_: IOException) {
                AnalysisClientResult.Failed(AnalysisFailure.Network)
              }
            continuation.resume(result)
          }
        },
      )
    }

  private class AttemptCount {
    var value = 0
  }

  /**
   * 1 回の呼び出しで送るリクエストを 1 回に限る。
   *
   * OkHttp は `retryOnConnectionFailure(false)` でも、503 に `Retry-After: 0` が付くと同じリクエストを
   * 送り直す。`Retry-After` は使わないので取り除き、それでも 2 回目が来たら送らずに失敗させる。
   */
  private object SingleAttempt : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
      val attempts = checkNotNull(chain.request().tag(AttemptCount::class.java))
      synchronized(attempts) {
        attempts.value += 1
        if (attempts.value > 1) throw IOException("Refusing to send the analysis request again")
      }
      return chain.proceed(chain.request()).newBuilder().removeHeader("Retry-After").build()
    }
  }
}
