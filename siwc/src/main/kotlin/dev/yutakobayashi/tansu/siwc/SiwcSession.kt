package dev.yutakobayashi.tansu.siwc

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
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
}

/** サインインが失敗した理由。トークンや認可コードの値は持たない。 */
sealed interface SiwcSignInError {
  /** コールバックの `state` が送った値と一致しない。別のアプリや古い認可からの応答として捨てる。 */
  data object StateMismatch : SiwcSignInError

  /** 利用者が拒否した、または認可サーバーがエラーを返した（`error` パラメーター）。 */
  data class AuthorizationFailed(val error: String) : SiwcSignInError

  /** コールバックに `code` が無い。 */
  data object MissingCode : SiwcSignInError

  /** コールバックに発行済みの client_id が無く、保存済みの値も無い。 */
  data object MissingClientId : SiwcSignInError

  /** コード・verifier・redirect_uri の不一致や期限切れ。新しい認可からやり直す。 */
  data object InvalidGrant : SiwcSignInError

  /** ID トークンが無い、または署名・`iss`・`aud`・`exp`・`nonce` などの検証を通らなかった。 */
  data class InvalidIdToken(val reason: IdTokenRejection) : SiwcSignInError

  /** 保存済みのアカウントと、新しい ID トークンの `sub` が一致しない。別のアカウントを使うにはサインアウトしてからやり直す。 */
  data object AccountMismatch : SiwcSignInError

  /** 付与スコープに `chatgpt.tokens.use.direct` が無い。プランで API を呼べない。 */
  data object InsufficientScope : SiwcSignInError

  /** `invalid_grant` 以外でトークンエンドポイントが拒否した。 */
  data class TokenRejected(val statusCode: Int, val error: String?) : SiwcSignInError

  data class ServerError(val statusCode: Int) : SiwcSignInError

  data object NetworkError : SiwcSignInError

  /** ブラウザを開けなかった（Custom Tabs に対応するブラウザが無いなど）。 */
  data object BrowserUnavailable : SiwcSignInError

  /** 決めた時間内にコールバックが来なかった。 */
  data object TimedOut : SiwcSignInError
}

sealed interface SiwcSignInResult {
  data object Success : SiwcSignInResult

  data class Failure(val error: SiwcSignInError) : SiwcSignInResult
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

  /** 通信の失敗など、時間を置けば更新できる可能性がある。保存済みのトークンは残す。 */
  data object TemporarilyUnavailable : AccessTokenResult
}

/**
 * SIWC のサインイン・トークンの更新・サインアウトをまとめる。
 *
 * 認可は `dynamic_agent_client` で始め、コールバックで返った発行済みの client_id を保存して交換と更新に使う。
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
  private val idTokenVerifier: SiwcIdTokenVerifier = SiwcIdTokenVerifier(endpoints.discoveryUrl),
  private val clock: () -> Long = System::currentTimeMillis,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val callbackTimeoutMillis: Long = DEFAULT_CALLBACK_TIMEOUT_MILLIS,
) {
  private val mutex = Mutex()
  private val _state = MutableStateFlow(store.read().toState())

  val state: StateFlow<SiwcAuthState> = _state.asStateFlow()

  private val _isSignedIn = MutableStateFlow(_state.value == SiwcAuthState.SignedIn)

  /** [state] が [SiwcAuthState.SignedIn] か。解析に使える状態かを表す。 */
  val isSignedIn: StateFlow<Boolean> = _isSignedIn.asStateFlow()

  /** 保存済みのアクセストークンの期限。サインインしていなければ `null`。 */
  suspend fun accessTokenExpiresAtMillis(): Long? =
    withContext(ioDispatcher) { mutex.withLock { store.read()?.tokens?.expiresAtMillis } }

  /**
   * サインインする。
   *
   * 先にループバックの待ち受けを始めてから [openAuthorization] に認可 URL を渡し、コールバックを 1 回だけ受ける。
   * [onCallbackReceived] はコールバックを受けた直後（トークン交換の前）に呼ぶ。アプリへ戻す処理に使う。
   */
  suspend fun signIn(
    openAuthorization: suspend (url: String) -> Boolean,
    onCallbackReceived: suspend () -> Unit = {},
  ): SiwcSignInResult {
    val previous = _state.value
    setState(SiwcAuthState.SigningIn)
    val result =
      try {
        runSignIn(openAuthorization, onCallbackReceived)
      } finally {
        // キャンセルされても SigningIn のまま残さない。
        if (_state.value == SiwcAuthState.SigningIn) setState(previous)
      }
    if (result is SiwcSignInResult.Success) setState(SiwcAuthState.SignedIn)
    return result
  }

  private suspend fun runSignIn(
    openAuthorization: suspend (url: String) -> Boolean,
    onCallbackReceived: suspend () -> Unit,
  ): SiwcSignInResult {
    val request = AuthorizationRequest.create()
    val server = withContext(ioDispatcher) { LoopbackCallbackServer.open() }
    val callback =
      server.use {
        if (!openAuthorization(request.authorizationUrl(server.redirectUri, endpoints))) {
          return failure(SiwcSignInError.BrowserUnavailable)
        }
        try {
          withTimeout(callbackTimeoutMillis) { server.receive(ioDispatcher) }
        } catch (_: TimeoutCancellationException) {
          return failure(SiwcSignInError.TimedOut)
        }
      }
    onCallbackReceived()
    if (callback["state"] != request.state) return failure(SiwcSignInError.StateMismatch)
    callback["error"]?.let {
      return failure(SiwcSignInError.AuthorizationFailed(it))
    }
    val code = callback["code"]?.takeIf { it.isNotEmpty() } ?: return failure(SiwcSignInError.MissingCode)

    return withContext(ioDispatcher) {
      mutex.withLock {
        val clientId =
          callback["client_id"]?.takeIf { it.isNotEmpty() && it != Siwc.DYNAMIC_CLIENT_ID }
            ?: store.read()?.clientId
            ?: return@withLock failure(SiwcSignInError.MissingClientId)
        val exchanged = tokenClient.exchangeCode(clientId, code, request.codeVerifier, server.redirectUri)
        val response =
          when (exchanged) {
            is TokenResult.Success -> exchanged.response
            is TokenResult.Rejected ->
              return@withLock failure(
                if (exchanged.error == INVALID_GRANT) {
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
        // 既存のアカウントで再サインインしたときは、別のアカウントの資格情報で置き換えない。
        val previousAccount = store.read()?.account
        if (
          previousAccount != null &&
            (previousAccount.issuer != identity.issuer || previousAccount.subject != identity.subject)
        ) {
          return@withLock failure(SiwcSignInError.AccountMismatch)
        }
        // トークン応答に scope が無ければ、コールバックで返った付与スコープを使う。
        val scope = response.scope ?: callback["scope"]
        if (!hasRequiredScope(scope)) return@withLock failure(SiwcSignInError.InsufficientScope)
        store.write(
          SiwcCredentials(
            clientId = clientId,
            tokens = response.toTokens(previousRefreshToken = null, scope = scope),
            account = SiwcAccount(identity.issuer, identity.subject, identity.email, idToken),
          )
        )
        SiwcSignInResult.Success
      }
    }
  }

  /**
   * 解析に使うアクセストークンを返す。期限の [REFRESH_MARGIN_MILLIS] 前を過ぎていたら更新してから返す。
   *
   * @param forceRefresh API が 401 を返したときなど、期限前でも更新する。
   */
  suspend fun accessToken(forceRefresh: Boolean = false): AccessTokenResult =
    withContext(ioDispatcher) {
      mutex.withLock {
        val stored = store.read() ?: return@withLock AccessTokenResult.SignedOut.also { publish(null) }
        val tokens = stored.tokens ?: return@withLock AccessTokenResult.ReauthRequired.also { publish(stored) }
        if (!forceRefresh && clock() < tokens.expiresAtMillis - REFRESH_MARGIN_MILLIS) {
          return@withLock AccessTokenResult.Available(tokens.accessToken)
        }
        val refreshToken = tokens.refreshToken ?: return@withLock requireReauth(stored)
        when (val refreshed = tokenClient.refresh(stored.clientId, refreshToken)) {
          is TokenResult.Success -> {
            val response = refreshed.response
            val scope = response.scope ?: tokens.scope
            if (!hasRequiredScope(scope)) return@withLock requireReauth(stored)
            val updated = stored.copy(tokens = response.toTokens(previousRefreshToken = refreshToken, scope = scope))
            store.write(updated)
            publish(updated)
            AccessTokenResult.Available(response.accessToken)
          }
          is TokenResult.Rejected -> requireReauth(stored)
          is TokenResult.ServerError,
          TokenResult.NetworkError -> AccessTokenResult.TemporarilyUnavailable
        }
      }
    }

  /**
   * 接続先が [rejectedAccessToken] を拒否した（401 / 403）。保存済みのトークンを捨て、再サインインを求める状態にする。
   *
   * 拒否されたトークンが既に別の値に置き換わっていれば（その間にサインインし直した場合など）何もしない。
   */
  suspend fun rejectAccessToken(rejectedAccessToken: String) {
    withContext(ioDispatcher) {
      mutex.withLock {
        val stored = store.read() ?: return@withLock
        if (stored.tokens?.accessToken == rejectedAccessToken) requireReauth(stored)
      }
    }
  }

  /** 保存したトークン・発行済みの client_id・アカウントを消す。以後は別のアカウントでサインインできる。 */
  suspend fun signOut() {
    withContext(ioDispatcher) {
      mutex.withLock {
        store.clear()
        publish(null)
      }
    }
  }

  /**
   * トークンだけを消す。client_id は再サインインのコールバックに無い場合に備えて残し、
   * アカウントは再サインインで同じアカウントかを確かめるために残す。
   */
  private fun requireReauth(stored: SiwcCredentials): AccessTokenResult {
    val updated = stored.copy(tokens = null)
    store.write(updated)
    publish(updated)
    return AccessTokenResult.ReauthRequired
  }

  private fun publish(credentials: SiwcCredentials?) {
    if (_state.value != SiwcAuthState.SigningIn) setState(credentials.toState())
  }

  private fun setState(state: SiwcAuthState) {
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
    /** 期限のこの時間前から更新する。解析 1 回（数秒）の途中で切れないよう余裕を取る。 */
    const val REFRESH_MARGIN_MILLIS = 5 * 60 * 1000L

    /** 応答に `expires_in` が無いときに使う値。E1 の実測値。 */
    const val DEFAULT_EXPIRES_IN_SECONDS = 3600L

    /** 利用者がブラウザで承認を終えるまで待つ時間。 */
    const val DEFAULT_CALLBACK_TIMEOUT_MILLIS = 10 * 60 * 1000L

    private const val INVALID_GRANT = "invalid_grant"

    internal fun hasRequiredScope(scope: String?): Boolean =
      scope?.split(' ', '+')?.contains(Siwc.REQUIRED_SCOPE) == true

    private fun SiwcCredentials?.toState(): SiwcAuthState =
      when {
        this == null -> SiwcAuthState.SignedOut
        tokens == null -> SiwcAuthState.ReauthRequired
        else -> SiwcAuthState.SignedIn
      }
  }
}
