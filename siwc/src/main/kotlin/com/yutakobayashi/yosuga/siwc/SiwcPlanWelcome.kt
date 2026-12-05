package com.yutakobayashi.yosuga.siwc

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 初回サインインの案内を閉じたかの保存先。 */
interface SiwcPlanWelcomeStore {
  fun isDismissed(): Boolean

  fun markDismissed()
}

class SharedPreferencesSiwcPlanWelcomeStore(private val preferences: SharedPreferences) : SiwcPlanWelcomeStore {
  override fun isDismissed(): Boolean = preferences.getBoolean(KEY_DISMISSED, false)

  override fun markDismissed() {
    preferences.edit(commit = true) { putBoolean(KEY_DISMISSED, true) }
  }

  companion object {
    /** モデルの選択と同じファイルに置く。 */
    const val FILE_NAME = SharedPreferencesSiwcModelStore.FILE_NAME
    private const val KEY_DISMISSED = "plan_welcome_dismissed"
  }
}

/**
 * 初めてサインインしたときにだけ出す、ChatGPT のプランを使うことの案内（UI/UX ガイドラインの
 * 「You're using your ChatGPT plan」）。
 *
 * 一度閉じたら、サインアウトしてサインインし直しても出さない。
 */
class SiwcPlanWelcome(private val store: SiwcPlanWelcomeStore) {
  private val _isDismissed = MutableStateFlow(store.isDismissed())

  val isDismissed: StateFlow<Boolean> = _isDismissed.asStateFlow()

  fun dismiss() {
    if (_isDismissed.value) return
    store.markDismissed()
    _isDismissed.value = true
  }
}
