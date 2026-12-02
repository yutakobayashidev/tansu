package dev.yutakobayashi.tansu.siwc

import dev.yutakobayashi.tansu.data.analysis.AnalysisClient
import dev.yutakobayashi.tansu.data.analysis.AnalysisClientResult
import dev.yutakobayashi.tansu.data.analysis.AnalysisFailure
import dev.yutakobayashi.tansu.data.auth.AuthMethod

/**
 * ChatGPT アカウントでサインインして接続する方式。
 *
 * サインイン済みなら、[session] のトークンと [model] を [ResponsesAnalysisClient] に束ねて返す。
 * トークンは解析のたびに送信直前で [SiwcSession.freshAccessToken] から受け取り、期限切れなら更新させる。
 */
class SiwcAuthMethod(
  private val session: SiwcSession,
  private val model: suspend () -> String = { Siwc.DEFAULT_MODEL },
  private val client: ResponsesAnalysisClient = ResponsesAnalysisClient(),
) : AuthMethod {
  override val id: String = Siwc.AUTH_METHOD_ID

  override suspend fun analysisClient(): AnalysisClient? {
    if (!session.isSignedIn()) return null
    val model = model()
    return AnalysisClient { image ->
      val token = session.freshAccessToken() ?: return@AnalysisClient AnalysisClientResult.Failed(AnalysisFailure.Authentication)
      client.analyze(token, model, image)
    }
  }
}
