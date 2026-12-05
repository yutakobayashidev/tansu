package com.yutakobayashi.yosuga.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yutakobayashi.yosuga.siwc.AccessTokenResult
import com.yutakobayashi.yosuga.siwc.SiwcAuthState
import com.yutakobayashi.yosuga.siwc.SiwcModelPreference
import com.yutakobayashi.yosuga.siwc.SiwcModelsResult
import com.yutakobayashi.yosuga.siwc.SiwcPlanWelcome
import com.yutakobayashi.yosuga.siwc.SiwcSignInError
import com.yutakobayashi.yosuga.siwc.SiwcSignInResult
import com.yutakobayashi.yosuga.siwc.SiwcSignOutResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** モデル一覧の取得状態。 */
sealed interface SiwcModelsState {
  /** サインインしていないので取得しない。 */
  data object Idle : SiwcModelsState

  data object Loading : SiwcModelsState

  data class Loaded(val slugs: List<String>) : SiwcModelsState

  data object Failed : SiwcModelsState
}

data class SiwcSettingsUiState(
  val authState: SiwcAuthState = SiwcAuthState.SignedOut,
  /** 直近のサインインが失敗した理由。成功した、または試していなければ `null`。 */
  val signInError: SiwcSignInError? = null,
  val model: String = "",
  val models: SiwcModelsState = SiwcModelsState.Idle,
  /** サインイン前の説明（同意画面）を出しているか。 */
  val isConsentVisible: Boolean = false,
  /** 初回サインインの案内（ChatGPT のプランを使うことの説明）を出しているか。 */
  val isPlanWelcomeVisible: Boolean = false,
  /** サインアウト（ChatGPT 側の revoke を含む）が進行中か。 */
  val isSigningOut: Boolean = false,
  /** 直近のサインアウトで、ChatGPT 側の接続の解除を確かめられなかったか。 */
  val isRevocationUnconfirmed: Boolean = false,
) {
  val isSignedIn: Boolean
    get() = authState == SiwcAuthState.SignedIn

  /** 選択肢に出すモデル。一覧に無くても選択中のモデルは残す。 */
  val modelOptions: List<String>
    get() {
      val loaded = (models as? SiwcModelsState.Loaded)?.slugs.orEmpty()
      return if (model.isEmpty() || model in loaded) loaded else listOf(model) + loaded
    }
}

/**
 * ChatGPT でサインインする方式の設定。サインイン状態の表示、サインイン・サインアウト、モデルの選択を扱う。
 *
 * サインインそのもの（ブラウザを開いてコールバックを待つ処理）は画面の寿命と切り離すため、
 * [startSignIn] に渡した関数がプロセスのスコープで行う。
 */
class SiwcSettingsViewModel(
  authState: StateFlow<SiwcAuthState>,
  lastSignInResult: StateFlow<SiwcSignInResult?>,
  private val modelPreference: SiwcModelPreference,
  private val accessToken: suspend () -> AccessTokenResult,
  private val listModels: suspend (accessToken: String) -> SiwcModelsResult,
  isSigningOut: StateFlow<Boolean>,
  lastSignOutResult: StateFlow<SiwcSignOutResult?>,
  private val signOut: () -> Unit,
  private val planWelcome: SiwcPlanWelcome,
) : ViewModel() {
  private val models = MutableStateFlow<SiwcModelsState>(SiwcModelsState.Idle)
  private val isConsentVisible = MutableStateFlow(false)
  private var loading: Job? = null

  // サインインに成功し、案内をまだ閉じていなければ出す。閉じたら保存し、以後のサインインでは出さない。
  private val isPlanWelcomeVisible =
    combine(lastSignInResult, planWelcome.isDismissed) { result, dismissed ->
      result == SiwcSignInResult.Success && !dismissed
    }

  val uiState: StateFlow<SiwcSettingsUiState> =
    combine(authState, lastSignInResult, modelPreference.model, models, isConsentVisible) {
        state,
        result,
        model,
        models,
        consent ->
        SiwcSettingsUiState(
          authState = state,
          signInError = (result as? SiwcSignInResult.Failure)?.error,
          model = model,
          models = if (state == SiwcAuthState.SignedIn) models else SiwcModelsState.Idle,
          isConsentVisible = consent,
        )
      }
      .combine(isPlanWelcomeVisible) { state, welcome -> state.copy(isPlanWelcomeVisible = welcome) }
      .combine(isSigningOut) { state, signingOut -> state.copy(isSigningOut = signingOut) }
      .combine(lastSignOutResult) { state, signOutResult ->
        state.copy(isRevocationUnconfirmed = signOutResult == SiwcSignOutResult.RevocationUnconfirmed)
      }
      .stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        SiwcSettingsUiState(authState = authState.value, model = modelPreference.model.value),
      )

  init {
    // サインインするたびに一覧を取り直す。サインアウトしたら捨てる。
    viewModelScope.launch {
      authState.collect { state ->
        if (state == SiwcAuthState.SignedIn) {
          if (models.value == SiwcModelsState.Idle) reloadModels()
        } else {
          loading?.cancel()
          models.value = SiwcModelsState.Idle
        }
      }
    }
  }

  /** サインインの前に、名刺画像の送り先と利用枠の説明を出す。 */
  fun requestSignIn() {
    isConsentVisible.value = true
  }

  fun dismissConsent() {
    isConsentVisible.value = false
  }

  /** 説明に同意したら、[startSignIn] でサインインを始める。 */
  fun acceptConsent(startSignIn: () -> Unit) {
    isConsentVisible.value = false
    startSignIn()
  }

  fun dismissPlanWelcome() {
    planWelcome.dismiss()
  }

  /** サインアウトは画面の寿命と切り離すため、[signOut] に渡した関数がプロセスのスコープで行う。 */
  fun signOut() {
    signOut.invoke()
  }

  fun selectModel(slug: String) {
    if (slug.isNotBlank()) modelPreference.select(slug)
  }

  /** モデル一覧を 1 回だけ取得する。自動では再試行しない。 */
  fun reloadModels() {
    loading?.cancel()
    models.value = SiwcModelsState.Loading
    loading =
      viewModelScope.launch {
        val token = accessToken() as? AccessTokenResult.Available
        models.value =
          when (val result = token?.let { listModels(it.accessToken) }) {
            is SiwcModelsResult.Success -> SiwcModelsState.Loaded(result.slugs)
            else -> SiwcModelsState.Failed
          }
      }
  }
}
