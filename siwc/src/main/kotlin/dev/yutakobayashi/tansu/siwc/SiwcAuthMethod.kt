package dev.yutakobayashi.tansu.siwc

import dev.yutakobayashi.tansu.data.analysis.AnalysisClient
import dev.yutakobayashi.tansu.data.analysis.AnalysisClientResult
import dev.yutakobayashi.tansu.data.analysis.AnalysisFailure
import dev.yutakobayashi.tansu.data.auth.AuthMethod

/**
 * ChatGPT アカウントでサインインして接続する方式。
 *
 * サインイン済みなら、トークンと [model] を [ResponsesAnalysisClient] に束ねて返す。
 * トークンは解析のたびに送信直前で [accessToken] から受け取る。期限が近ければ [SiwcSession.accessToken] が更新してから返す。
 * 自動リトライはしないので、401 を受けても強制更新して送り直すことはしない。接続先がトークンを拒否したら
 * [rejectAccessToken] に渡し、再サインインが要る状態にする。設定画面のサインイン状態を、解析の失敗の案内と揃えるため。
 */
class SiwcAuthMethod(
  private val authState: () -> SiwcAuthState,
  private val accessToken: suspend () -> AccessTokenResult,
  private val model: suspend () -> String = { Siwc.DEFAULT_MODEL },
  private val client: ResponsesAnalysisClient = ResponsesAnalysisClient(),
  private val rejectAccessToken: suspend (accessToken: String) -> Unit = {},
) : AuthMethod {
  constructor(
    session: SiwcSession,
    model: suspend () -> String = { Siwc.DEFAULT_MODEL },
    client: ResponsesAnalysisClient = ResponsesAnalysisClient(),
  ) : this({ session.state.value }, { session.accessToken() }, model, client, session::rejectAccessToken)

  override val id: String = Siwc.AUTH_METHOD_ID

  override suspend fun analysisClient(): AnalysisClient? {
    if (authState() != SiwcAuthState.SignedIn) return null
    val model = model()
    return AnalysisClient { image ->
      when (val token = accessToken()) {
        is AccessTokenResult.Available ->
          client.analyze(token.accessToken, model, image).also { result ->
            if (result == AnalysisClientResult.Failed(AnalysisFailure.ReauthenticationRequired)) {
              rejectAccessToken(token.accessToken)
            }
          }
        AccessTokenResult.SignedOut,
        AccessTokenResult.ReauthRequired -> AnalysisClientResult.Failed(AnalysisFailure.ReauthenticationRequired)
        AccessTokenResult.TemporarilyUnavailable -> AnalysisClientResult.Failed(AnalysisFailure.Network)
      }
    }
  }

  companion object {
    /** サインインしていない状態で固定した方式。サインインの画面をまだ配線していないビルドで登録する。 */
    fun signedOut(): SiwcAuthMethod = SiwcAuthMethod({ SiwcAuthState.SignedOut }, { AccessTokenResult.SignedOut })
  }
}
