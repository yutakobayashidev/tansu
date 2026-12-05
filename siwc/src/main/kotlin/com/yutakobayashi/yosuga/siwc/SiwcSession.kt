package com.yutakobayashi.yosuga.siwc

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** 保存済みの資格情報から見た、SIWC のサインイン状態。 */
sealed interface SiwcAuthState {
  data object SignedOut : SiwcAuthState

  data object SigningIn : SiwcAuthState

  data object SignedIn : SiwcAuthState

  /** アクセストークンを更新できなかった。再サインインするまで解析に使えない。 */
  data object ReauthRequired : SiwcAuthState

  /**
   * ChatGPT のプランを使う許可が無い。同意を断ったか、付与スコープに `chatgpt.tokens.use.direct` が無かった。
   *
   * 解析には使わない。利用者は API キーの接続に切り替えるか、もう一度許可する。
   */
  data object PlanUsageDisabled : SiwcAuthState
}

/** サインインが失敗した理由。トークンや認可コードの値は持たない。 */
sealed interface SiwcSignInError {
  /** コールバックの `state` が送った値と一致しない。別のアプリや古い認可からの応答として捨てる。 */
  data object StateMismatch : SiwcSignInError

  /** 認可サーバーがエラーを返した（`error` パラメーター）。同意を断った `access_denied` はここに入れない。 */
  data class AuthorizationFailed(val error: String) : SiwcSignInError

  /** コールバックに `code` が無い。 */
  data object MissingCode : SiwcSignInError

  /** 初回の登録で、コールバックに発行済みの client_id が無い。登録が完了していない。 */
  data object MissingClientId : SiwcSignInError

  /** 再認可のコールバックが、送ったものと違う client_id を返した。保存済みの登録を置き換えない。 */
  data object ClientIdMismatch : SiwcSignInError

  /** コード・verifier・redirect_uri の不一致や期限切れ。新しい認可からやり直す。 */
  data object InvalidGrant : SiwcSignInError

  /** ID トークンが無い、または署名・`iss`・`aud`・`exp`・`nonce` などの検証を通らなかった。 */
  data class InvalidIdToken(val reason: IdTokenRejection) : SiwcSignInError

  /** 保存済みのアカウントと、新しい ID トークンの `sub` が一致しない。保存済みの登録は置き換えない。 */
  data object AccountMismatch : SiwcSignInError

  /** `invalid_grant` 以外でトークンエンドポイントが拒否した。 */
  data class TokenRejected(val statusCode: Int, val error: String?) : SiwcSignInError

  data class ServerError(val statusCode: Int) : SiwcSignInError

  data object NetworkError : SiwcSignInError

  /** 保存した資格情報を今は読めない（[SiwcStoreUnavailableException]）。何も変えていない。 */
  data object StorageUnavailable : SiwcSignInError

  /** ブラウザを開けなかった（Custom Tabs に対応するブラウザが無いなど）。 */
  data object BrowserUnavailable : SiwcSignInError

  /** 決めた時間内にコールバックが来なかった。 */
  data object TimedOut : SiwcSignInError
}

sealed interface SiwcSignInResult {
  data object Success : SiwcSignInResult

  /**
   * サインインは失敗にしないが、プランを使う許可が得られなかった（同意を断った、またはスコープが付与されなかった）。
   * 状態は [SiwcAuthState.PlanUsageDisabled] になる。
   */
  data object PlanUsageDeclined : SiwcSignInResult

  data class Failure(val error: SiwcSignInError) : SiwcSignInResult
}

/** サインアウトの結果。どちらの場合も端末のトークンは消している。 */
sealed interface SiwcSignOutResult {
  /** ChatGPT 側のセッションを無効にできた。端末にリフレッシュトークンが無く、無効にするものが無かった場合も含む。 */
  data object SignedOut : SiwcSignOutResult

  /**
   * ChatGPT 側のセッションを無効にできたかを確かめられなかった（通信の失敗・5xx が続いた、または拒否された）。
   * 利用者は ChatGPT の設定から接続を解除できる。
   */
  data object RevocationUnconfirmed : SiwcSignOutResult

  /** 保存した資格情報を今は読めず、サインアウトできなかった。サインインしたままである。 */
  data object StorageUnavailable : SiwcSignOutResult
}

/** 解析に使うアクセストークンの取得結果。 */
sealed interface AccessTokenResult {
  class Available(val accessToken: String) : AccessTokenResult {
    override fun toString(): String = "Available(***)"
  }

  /** サインインしていない。 */
  data object SignedOut : AccessTokenResult

  /** 更新に失敗し、再サインインが要る。 */
  data object ReauthRequired : AccessTokenResult

  /** トークンはあるが、プランを使う許可が無い（[SiwcAuthState.PlanUsageDisabled]）。 */
  data object PlanUsageDisabled : AccessTokenResult

  /** 通信の失敗など、時間を置けば更新できる可能性がある。保存済みのトークンは残す。 */
  data object TemporarilyUnavailable : AccessTokenResult
}

/**
 * SIWC のサインイン・トークンの更新・サインアウトをまとめる。
 *
 * 初回の認可は `dynamic_agent_client` で始め、コールバックで返った発行済みの client_id を保存して交換と更新に使う。
 * 2 回目以降（サインアウトの後を含む）は、保存済みの client_id と端末の `ext_agent_host_id` で再認可し、
 * ChatGPT 側に登録を増やさない。
 * 認可ごとの使い捨ての値（verifier・state・nonce）はメモリにだけ置くので、承認中にプロセスが終了したら
 * その認可は完了できない。その場合も保存済みの状態は変わらず、利用者は最初からやり直せる。
 *
 * コードを交換したら、ID トークンを検証し、保存済みのアカウントと `sub` が一致するかを確かめてから保存する。
 * どれかが通らなければ何も保存しない。
 */
class SiwcSession(
  private val store: SiwcCredentialStore,
  private val tokenClient: SiwcTokenClient = SiwcTokenClient(),
  private val endpoints: SiwcEndpoints = SiwcEndpoints.Default,
  private val idTokenVerifier: SiwcIdTokenVerifier =
    SiwcIdTokenVerifier(endpoints.discoveryUrl, expectedIssuer = endpoints.issuer),
  private val clock: () -> Long = System::currentTimeMillis,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val callbackTimeoutMillis: Long = DEFAULT_CALLBACK_TIMEOUT_MILLIS,
  private val revocationClient: SiwcRevocationClient = SiwcRevocationClient(endpoints.discoveryUrl),
  /** revoke を再試行する前に待つ時間。要素の数が再試行の回数になる。 */
  private val revocationRetryDelaysMillis: List<Long> = DEFAULT_REVOCATION_RETRY_DELAYS_MILLIS,
  private val sleep: suspend (millis: Long) -> Unit = { delay(it) },
) {
  private val mutex = Mutex()
  // 起動時に資格情報を読めなくても、消さずにサインアウトとして始める。次に読めたときの状態で置き換わる。
  private val _state = MutableStateFlow(readOrNullIfUnavailable().toState())

  val state: StateFlow<SiwcAuthState> = _state.asStateFlow()

  private val _isSignedIn = MutableStateFlow(_state.value == SiwcAuthState.SignedIn)

  /** [state] が [SiwcAuthState.SignedIn] か。解析に使える状態かを表す。 */
  val isSignedIn: StateFlow<Boolean> = _isSignedIn.asStateFlow()

  /** 保存済みのアクセストークンの期限。サインインしていなければ `null`。 */
  suspend fun accessTokenExpiresAtMillis(): Long? =
    withContext(ioDispatcher) { mutex.withLock { readOrNullIfUnavailable()?.selected?.tokens?.expiresAtMillis } }

  private fun readOrNullIfUnavailable(): SiwcStoredState? =
    try {
      store.read()
    } catch (_: SiwcStoreUnavailableException) {
      null
    }

  /**
   * サインインする。
   *
   * 先にループバックの待ち受けを始めてから [openAuthorization] に認可 URL を渡し、コールバックを 1 回だけ受ける。
   * [onCallbackReceived] はコールバックを受けた直後（トークン交換の前）に呼ぶ。アプリへ戻す処理に使う。
   *
   * [SiwcAuthState.PlanUsageDisabled] から始めたときは、もう一度許可を求める。同意画面を出させる（`prompt=consent`）。
   */
  suspend fun signIn(
    openAuthorization: suspend (url: String) -> Boolean,
    onCallbackReceived: suspend () -> Unit = {},
  ): SiwcSignInResult {
    // 進行中のサインインを取り消してやり直すときも、サインインを始める前の状態を基準にする。
    val previous = settledState
    setState(SiwcAuthState.SigningIn)
    val result =
      try {
        runSignIn(openAuthorization, onCallbackReceived, reconsent = previous == SiwcAuthState.PlanUsageDisabled)
      } catch (_: SiwcStoreUnavailableException) {
        failure(SiwcSignInError.StorageUnavailable)
      } finally {
        // キャンセルされても SigningIn のまま残さない。
        if (_state.value == SiwcAuthState.SigningIn) setState(previous)
      }
    when (result) {
      SiwcSignInResult.Success -> setState(SiwcAuthState.SignedIn)
      SiwcSignInResult.PlanUsageDeclined -> setState(SiwcAuthState.PlanUsageDisabled)
      is SiwcSignInResult.Failure -> Unit
    }
    return result
  }

  private suspend fun runSignIn(
    openAuthorization: suspend (url: String) -> Boolean,
    onCallbackReceived: suspend () -> Unit,
    reconsent: Boolean,
  ): SiwcSignInResult {
    val request = withContext(ioDispatcher) { mutex.withLock { prepareRequest(requestConsent = reconsent) } }
    val server = withContext(ioDispatcher) { LoopbackCallbackServer.open() }
    val callback =
      server.use {
        if (!openAuthorization(request.authorizationUrl(server.redirectUri, endpoints))) {
          return failure(SiwcSignInError.BrowserUnavailable)
        }
        try {
          withTimeout(callbackTimeoutMillis) { server.receive(request.state, ioDispatcher) }
        } catch (_: TimeoutCancellationException) {
          return failure(SiwcSignInError.TimedOut)
        }
      }
    onCallbackReceived()
    if (callback["state"] != request.state) return failure(SiwcSignInError.StateMismatch)
    callback["error"]?.let {
      // 同意を断ったのはサインインの失敗ではない。プランを使わない状態にし、API キーかもう一度の許可を選ばせる。
      if (it == ACCESS_DENIED) {
        withContext(ioDispatcher) {
          mutex.withLock {
            val saved = store.read() ?: SiwcStoredState(hostId = request.hostId)
            store.write(saved.copy(planUsageDeclined = true))
          }
        }
        return SiwcSignInResult.PlanUsageDeclined
      }
      return failure(SiwcSignInError.AuthorizationFailed(it))
    }
    val code = callback["code"]?.takeIf { it.isNotEmpty() } ?: return failure(SiwcSignInError.MissingCode)

    val returnedClientId = callback["client_id"]?.takeIf { it.isNotEmpty() }
    val clientId =
      if (request.isRegistration) {
        returnedClientId?.takeIf { it != Siwc.DYNAMIC_CLIENT_ID } ?: return failure(SiwcSignInError.MissingClientId)
      } else {
        // 再認可のコールバックは client_id を省くことがある。その場合は送った値を使う。
        if (returnedClientId != null && returnedClientId != request.clientId) {
          return failure(SiwcSignInError.ClientIdMismatch)
        }
        request.clientId
      }

    return withContext(ioDispatcher) {
      mutex.withLock {
        val exchanged = tokenClient.exchangeCode(clientId, code, request.codeVerifier, server.redirectUri)
        val response =
          when (exchanged) {
            is TokenResult.Success -> exchanged.response
            is TokenResult.Rejected ->
              return@withLock failure(
                if (exchanged.error == INVALID_GRANT) {
                  retainedClientId = clientId
                  SiwcSignInError.InvalidGrant
                } else {
                  SiwcSignInError.TokenRejected(exchanged.statusCode, exchanged.error)
                }
              )
            is TokenResult.ServerError -> return@withLock failure(SiwcSignInError.ServerError(exchanged.statusCode))
            TokenResult.NetworkError -> return@withLock failure(SiwcSignInError.NetworkError)
          }
        val idToken =
          response.idToken
            ?: return@withLock failure(SiwcSignInError.InvalidIdToken(IdTokenRejection.Missing))
        val identity =
          when (val verified = idTokenVerifier.verify(idToken, clientId, request.nonce, clock())) {
            is IdTokenVerification.Verified -> verified.identity
            is IdTokenVerification.Rejected -> return@withLock failure(SiwcSignInError.InvalidIdToken(verified.reason))
            is IdTokenVerification.ServerError -> return@withLock failure(SiwcSignInError.ServerError(verified.statusCode))
            IdTokenVerification.NetworkError -> return@withLock failure(SiwcSignInError.NetworkError)
          }
        // 既存の登録で再サインインしたときは、別のアカウントの資格情報で置き換えない。
        val saved = store.read()
        val previousAccount = saved?.registrations?.firstOrNull { it.clientId == clientId }?.account
        if (
          previousAccount != null &&
            (previousAccount.issuer != identity.issuer || previousAccount.subject != identity.subject)
        ) {
          return@withLock failure(SiwcSignInError.AccountMismatch)
        }
        // プランを使えるかは、トークン応答の付与スコープで決める（公式 Sign in の 3）。
        // コールバックの `scope` はブラウザを通った値なので使わない。
        val scope = response.scope
        // スコープが足りなくてもサインインは残し、プランを使わない状態にする（公式 Errors and recovery）。
        val registration =
          SiwcCredentials(
            clientId = clientId,
            tokens = response.toTokens(previousRefreshToken = null, scope = scope),
            account = SiwcAccount(identity.issuer, identity.subject, identity.email),
            idToken = idToken,
          )
        retainedClientId = null
        store.write(
          (saved ?: SiwcStoredState(hostId = request.hostId))
            .copy(hostId = saved?.hostId ?: request.hostId, selectedClientId = clientId, planUsageDeclined = false)
            .withRegistration(registration)
        )
        if (hasRequiredScope(scope)) SiwcSignInResult.Success else SiwcSignInResult.PlanUsageDeclined
      }
    }
  }

  /**
   * 解析に使うアクセストークンを返す。期限の [REFRESH_MARGIN_MILLIS] 前を過ぎていたら更新してから返す。
   *
   * @param forceRefresh API が 401 を返したときなど、期限前でも更新する。
   */
  suspend fun accessToken(forceRefresh: Boolean = false): AccessTokenResult =
    try {
      readAccessToken(forceRefresh)
    } catch (_: SiwcStoreUnavailableException) {
      // 資格情報を今は読めない。消さずに、あとでもう一度試せる失敗として返す。
      AccessTokenResult.TemporarilyUnavailable
    }

  private suspend fun readAccessToken(forceRefresh: Boolean): AccessTokenResult =
    withContext(ioDispatcher) {
      mutex.withLock {
        val saved = store.read()
        // 起動時に読めなかった場合に備え、読めた状態を反映する。
        publish(saved)
        val declined = saved?.planUsageDeclined == true
        val stored =
          saved?.selected
            ?: return@withLock (if (declined) AccessTokenResult.PlanUsageDisabled else AccessTokenResult.SignedOut)
              .also { publish(saved) }
        val tokens =
          stored.tokens
            ?: return@withLock when {
                declined -> AccessTokenResult.PlanUsageDisabled
                stored.idToken == null && saved.hostId != null -> AccessTokenResult.SignedOut
                else -> AccessTokenResult.ReauthRequired
              }
              .also { publish(saved) }
        if (!hasRequiredScope(tokens.scope)) return@withLock AccessTokenResult.PlanUsageDisabled.also { publish(saved) }
        if (!forceRefresh && clock() < tokens.expiresAtMillis - REFRESH_MARGIN_MILLIS) {
          return@withLock AccessTokenResult.Available(tokens.accessToken)
        }
        val refreshToken = tokens.refreshToken ?: return@withLock requireReauth(saved, stored)
        when (val refreshed = tokenClient.refresh(stored.clientId, refreshToken)) {
          is TokenResult.Success -> {
            val response = refreshed.response
            val scope = response.scope ?: tokens.scope
            val updated =
              saved.withRegistration(
                stored.copy(tokens = response.toTokens(previousRefreshToken = refreshToken, scope = scope))
              )
            store.write(updated)
            publish(updated)
            if (hasRequiredScope(scope)) AccessTokenResult.Available(response.accessToken)
            else AccessTokenResult.PlanUsageDisabled
          }
          // 使えなくなったリフレッシュトークンのときだけ捨てる。`invalid_client`・429 などの
          // ほかの拒否では資格情報を消さない（公式 Errors and recovery の Refresh errors）。
          is TokenResult.Rejected ->
            if (refreshed.error in UNUSABLE_REFRESH_TOKEN_ERRORS) requireReauth(saved, stored)
            else AccessTokenResult.TemporarilyUnavailable
          is TokenResult.ServerError,
          TokenResult.NetworkError -> AccessTokenResult.TemporarilyUnavailable
        }
      }
    }

  /**
   * 接続先が [rejectedAccessToken] を拒否した（401 など）。保存済みのトークンを捨て、再サインインを求める状態にする。
   *
   * 拒否されたトークンが既に別の値に置き換わっていれば（その間にサインインし直した場合など）何もしない。
   */
  suspend fun rejectAccessToken(rejectedAccessToken: String) {
    withContext(ioDispatcher) {
      mutex.withLock {
        val saved = readOrNullIfUnavailable() ?: return@withLock
        val stored = saved.selected ?: return@withLock
        if (stored.tokens?.accessToken == rejectedAccessToken) requireReauth(saved, stored)
      }
    }
  }

  /**
   * サインアウトする。リフレッシュトークンを revoke してから、アクセス・リフレッシュ・ID トークンだけを消す。
   *
   * revoke は通信の失敗と 5xx のときだけ、[revocationRetryDelaysMillis] の間隔で再試行する。
   * 最後まで確かめられなくても端末のトークンは消し、[SiwcSignOutResult.RevocationUnconfirmed] を返す。
   * revoke の間はロックを持ち続け、トークンの更新と解析のトークン取得を待たせる。
   *
   * 発行済みの client_id とアカウントの対応、端末の `ext_agent_host_id` は残し、次のサインインで同じ登録を使う。
   * ID トークンを消すので、次のサインインでは `id_token_hint` を送らず、残したメールアドレスを `login_hint` に使う。
   */
  suspend fun signOut(): SiwcSignOutResult =
    try {
      revokeAndClear()
    } catch (_: SiwcStoreUnavailableException) {
      SiwcSignOutResult.StorageUnavailable
    }

  private suspend fun revokeAndClear(): SiwcSignOutResult =
    withContext(ioDispatcher) {
      mutex.withLock {
        val saved = store.read() ?: return@withLock SiwcSignOutResult.SignedOut.also { publish(null) }
        val stored =
          saved.selected
            ?: return@withLock SiwcSignOutResult.SignedOut.also {
              val cleared = saved.copy(planUsageDeclined = false)
              store.write(cleared)
              publish(cleared)
            }
        val revoked = stored.tokens?.refreshToken?.let { revoke(stored.clientId, it) } ?: true
        val updated = saved.withRegistration(stored.copy(tokens = null, idToken = null)).copy(planUsageDeclined = false)
        store.write(updated)
        publish(updated)
        if (revoked) SiwcSignOutResult.SignedOut else SiwcSignOutResult.RevocationUnconfirmed
      }
    }

  /** revoke が 200 で確かめられたら `true`。 */
  private suspend fun revoke(clientId: String, refreshToken: String): Boolean {
    for (attempt in 0..revocationRetryDelaysMillis.size) {
      if (attempt > 0) sleep(revocationRetryDelaysMillis[attempt - 1])
      when (val result = revocationClient.revoke(clientId, refreshToken)) {
        RevocationResult.Revoked -> return true
        is RevocationResult.Rejected -> return false
        is RevocationResult.ServerError -> if (result.statusCode !in 500..599) return false
        RevocationResult.NetworkError -> Unit
      }
    }
    return false
  }

  /**
   * 端末の `ext_agent_host_id` を用意し、選択中の登録があれば再認可、無ければ新しい登録の認可を作る。
   *
   * 公式の手順に合わせ、識別子は認可を始める前に保存する。
   */
  /**
   * 新しい登録のコード交換が `invalid_grant` で失敗したときの、発行済みの client_id。
   * 次の認可で使い、使われない登録を増やさない（公式 Sign in の 3）。保存はせず、プロセスの間だけ持つ。
   * [mutex] の中で読み書きする。
   */
  private var retainedClientId: String? = null

  private fun prepareRequest(requestConsent: Boolean): AuthorizationRequest {
    val saved = store.read()
    val hostId =
      saved?.hostId
        ?: AuthorizationRequest.newHostId().also { hostId ->
          store.write(saved?.copy(hostId = hostId) ?: SiwcStoredState(hostId = hostId))
        }
    val registration = saved?.selected ?: retainedClientId?.let { SiwcCredentials(clientId = it, tokens = null) }
    return AuthorizationRequest.create(hostId, registration, requestConsent)
  }

  /**
   * トークンだけを消す。client_id は再サインインで送るために残し、
   * アカウントと ID トークンは再サインインで同じアカウントかを確かめ、ヒントとして送るために残す。
   */
  private fun requireReauth(saved: SiwcStoredState, stored: SiwcCredentials): AccessTokenResult {
    val updated = saved.withRegistration(stored.copy(tokens = null))
    store.write(updated)
    publish(updated)
    return AccessTokenResult.ReauthRequired
  }

  private fun publish(saved: SiwcStoredState?) {
    if (_state.value != SiwcAuthState.SigningIn) setState(saved.toState())
  }

  /** サインイン中（[SiwcAuthState.SigningIn]）を除いた、直近の状態。 */
  @Volatile private var settledState: SiwcAuthState = _state.value

  private fun setState(state: SiwcAuthState) {
    if (state != SiwcAuthState.SigningIn) settledState = state
    _state.value = state
    _isSignedIn.value = state == SiwcAuthState.SignedIn
  }

  private fun TokenResponse.toTokens(previousRefreshToken: String?, scope: String?): SiwcTokens =
    SiwcTokens(
      accessToken = accessToken,
      refreshToken = refreshToken ?: previousRefreshToken,
      expiresAtMillis = clock() + (expiresInSeconds ?: DEFAULT_EXPIRES_IN_SECONDS) * 1000,
      scope = scope,
    )

  private fun failure(error: SiwcSignInError) = SiwcSignInResult.Failure(error)

  companion object {
    /** リフレッシュトークンがもう使えないことを表す、更新のエラーコード（公式 Errors and recovery）。 */
    private val UNUSABLE_REFRESH_TOKEN_ERRORS =
      setOf(
        "invalid_grant",
        "invalid_refresh_token",
        "token_expired",
        "refresh_token_expired",
        "refresh_token_invalidated",
        "refresh_token_reused",
      )

    /** 期限のこの時間前から更新する。解析 1 回（数秒）の途中で切れないよう余裕を取る。 */
    const val REFRESH_MARGIN_MILLIS = 5 * 60 * 1000L

    /** 応答に `expires_in` が無いときに使う値。E1 の実測値。 */
    const val DEFAULT_EXPIRES_IN_SECONDS = 3600L

    /** revoke を再試行する間隔。最初の 1 回と合わせて 3 回まで送る。 */
    val DEFAULT_REVOCATION_RETRY_DELAYS_MILLIS = listOf(1_000L, 3_000L)

    /** 利用者がブラウザで承認を終えるまで待つ時間。 */
    const val DEFAULT_CALLBACK_TIMEOUT_MILLIS = 10 * 60 * 1000L

    private const val INVALID_GRANT = "invalid_grant"

    /** 利用者が同意を断った（RFC 6749 §4.1.2.1）。 */
    private const val ACCESS_DENIED = "access_denied"

    internal fun hasRequiredScope(scope: String?): Boolean =
      scope?.split(' ', '+')?.contains(Siwc.REQUIRED_SCOPE) == true

    /**
     * 選択中の登録から状態を決める。トークンが無くても ID トークンが残っていれば、サインアウトではなく
     * 更新に失敗した状態である（サインアウトは ID トークンも消す）。
     */
    private fun SiwcStoredState?.toState(): SiwcAuthState {
      val selected = this?.selected
      return when {
        selected?.tokens != null ->
          if (hasRequiredScope(selected.tokens.scope)) SiwcAuthState.SignedIn else SiwcAuthState.PlanUsageDisabled
        this?.planUsageDeclined == true -> SiwcAuthState.PlanUsageDisabled
        selected == null -> SiwcAuthState.SignedOut
        // 端末の識別子が無いのは #59 より前の形式。その形式でトークンが無いのは更新に失敗した後だけである
        // （当時のサインアウトは保存値ごと消した）。
        selected.idToken != null || this.hostId == null -> SiwcAuthState.ReauthRequired
        else -> SiwcAuthState.SignedOut
      }
    }
  }
}
