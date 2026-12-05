package com.yutakobayashi.yosuga.data.auth

import android.content.SharedPreferences
import androidx.core.content.edit
import com.yutakobayashi.yosuga.data.analysis.AnalysisClient
import com.yutakobayashi.yosuga.data.analysis.AnalysisClientProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn

/** 選んだ認証方式の識別子の保存先。 */
interface AuthMethodSelectionStore {
  fun read(): String?

  fun write(id: String)
}

class SharedPreferencesAuthMethodSelectionStore(private val preferences: SharedPreferences) :
  AuthMethodSelectionStore {
  override fun read(): String? = preferences.getString(KEY_SELECTED, null)

  override fun write(id: String) {
    preferences.edit(commit = true) { putString(KEY_SELECTED, id) }
  }

  companion object {
    const val FILE_NAME = "auth_method"
    private const val KEY_SELECTED = "selected"
  }
}

/**
 * 利用者が選んだ認証方式。解析には選んだ方式だけを使い、ほかの方式が設定済みでも使わない。
 *
 * 保存済みの識別子がこのビルドに無い（SIWC を選んだ後にフラグ無効のビルドを入れたなど）場合や、
 * まだ選んでいない場合は、最初に登録した方式（BYO）を使う。
 *
 * @param scope [isReady] を最新に保つためのスコープ。アプリ全体で 1 つだけ作る。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthMethodSelection(
  private val registry: AuthMethodRegistry,
  private val store: AuthMethodSelectionStore,
  scope: CoroutineScope,
) : AnalysisClientProvider {
  /** このビルドで選べる認証方式。1 つしか無ければ、設定画面に選択を出さない。 */
  val methods: List<AuthMethod> = registry.methods

  private val _selectedId = MutableStateFlow(resolve(store.read()).id)

  val selectedId: StateFlow<String> = _selectedId.asStateFlow()

  /** 選んだ認証方式が解析に使える状態か（AC13）。 */
  val isReady: StateFlow<Boolean> =
    _selectedId
      .flatMapLatest { resolve(it).isReady }
      .stateIn(scope, SharingStarted.Eagerly, resolve(_selectedId.value).isReady.value)

  val selected: AuthMethod
    get() = resolve(_selectedId.value)

  /** [id] の方式を選んで保存する。このビルドに無い方式は選べない。 */
  fun select(id: String) {
    require(registry[id] != null) { "認証方式 $id はこのビルドに無い" }
    store.write(id)
    _selectedId.value = id
  }

  override suspend fun analysisClient(): AnalysisClient? = selected.analysisClient()

  private fun resolve(id: String?): AuthMethod = id?.let { registry[it] } ?: registry.methods.first()
}
