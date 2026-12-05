package com.yutakobayashi.yosuga.siwc

import com.yutakobayashi.yosuga.data.analysis.AnalysisClient
import com.yutakobayashi.yosuga.data.analysis.AnalysisClientResult
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import com.yutakobayashi.yosuga.data.auth.AuthMethod
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * ChatGPT アカウントでサインインして接続する方式。
 *
 * サインイン済みなら、トークンと [model] を [ResponsesAnalysisClient] に束ねて返す。
 * トークンは解析のたびに送信直前で [accessToken] から受け取る。期限が近ければ [SiwcSession.accessToken] が更新してから返す。
 * 自動リトライはしないので、401 を受けても強制更新して送り直すことはしない。接続先がトークンを拒否したら
 * [rejectAccessToken] に渡し、再サインインが要る状態にする。拒否は 401 など再サインインで直るものに限り、
 * 403 や 503 では資格情報を残す。設定画面のサインイン状態を、解析の失敗の案内と揃えるため。
 */
class SiwcAuthMethod(
  /** サインイン済みか。[SiwcSession.isSignedIn] を渡す。 */
  override val isReady: StateFlow<Boolean>,
  private val accessToken: suspend () -> AccessTokenResult,
  private val model: suspend () -> String = { Siwc.DEFAULT_MODEL },
  private val client: ResponsesAnalysisClient = ResponsesAnalysisClient(),
  private val rejectAccessToken: suspend (accessToken: String) -> Unit = {},
) : AuthMethod {
  constructor(
    session: SiwcSession,
    model: suspend () -> String = { Siwc.DEFAULT_MODEL },
    client: ResponsesAnalysisClient = ResponsesAnalysisClient(),
  ) : this(session.isSignedIn, { session.accessToken() }, model, client, session::rejectAccessToken)

  override val id: String = Siwc.AUTH_METHOD_ID

  override suspend fun analysisClient(): AnalysisClient? {
    if (!isReady.value) return null
    val model = model()
    return AnalysisClient.of(model) { images ->
      when (val token = accessToken()) {
        is AccessTokenResult.Available ->
          client.analyze(token.accessToken, model, images).also { result ->
            if (result == AnalysisClientResult.Failed(AnalysisFailure.ReauthenticationRequired)) {
              rejectAccessToken(token.accessToken)
            }
          }
        AccessTokenResult.SignedOut,
        AccessTokenResult.ReauthRequired -> AnalysisClientResult.Failed(AnalysisFailure.ReauthenticationRequired)
        // isReady が false になるので、ここへ来るのは解析を始めた後で状態が変わった場合だけである。
        // サインインし直しでは直らないので、もう一度許可するか API キーの接続に切り替える案内にする。
        AccessTokenResult.PlanUsageDisabled -> AnalysisClientResult.Failed(AnalysisFailure.PlanUsageNotAllowed)
        AccessTokenResult.TemporarilyUnavailable -> AnalysisClientResult.Failed(AnalysisFailure.Network)
      }
    }
  }

  companion object {
    /** サインインしていない状態で固定した方式。テストで使う。 */
    fun signedOut(): SiwcAuthMethod = SiwcAuthMethod(MutableStateFlow(false), { AccessTokenResult.SignedOut })
  }
}
