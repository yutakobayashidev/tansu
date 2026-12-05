package com.yutakobayashi.tansu.data.auth

import android.content.Context
import com.yutakobayashi.tansu.siwc.SharedPreferencesSiwcModelStore
import com.yutakobayashi.tansu.siwc.SharedPreferencesSiwcPlanWelcomeStore
import com.yutakobayashi.tansu.siwc.SiwcAuthMethod
import com.yutakobayashi.tansu.siwc.SiwcModelPreference
import com.yutakobayashi.tansu.siwc.SiwcModelsClient
import com.yutakobayashi.tansu.siwc.SiwcPlanWelcome
import com.yutakobayashi.tansu.siwc.SiwcSignInLauncher

/** `tansu.siwc=true` のビルドに入る。SIWC モジュールの認証方式を登録する。 */
internal fun registerFlaggedAuthMethods(registry: AuthMethodRegistry, context: Context) {
  val siwc = SiwcDependencies.get(context)
  registry.register(SiwcAuthMethod(siwc.launcher.session, model = { siwc.modelPreference.model.value }))
}

/** 認証方式の登録と設定画面で共有する、SIWC の依存。プロセスで 1 つだけ作る。 */
internal class SiwcDependencies private constructor(context: Context) {
  /** サインインの開始と、保存済みのトークンを持つセッション。 */
  val launcher: SiwcSignInLauncher = SiwcSignInLauncher.get(context)

  val modelPreference: SiwcModelPreference =
    SiwcModelPreference(
      SharedPreferencesSiwcModelStore(
        context.applicationContext.getSharedPreferences(SharedPreferencesSiwcModelStore.FILE_NAME, Context.MODE_PRIVATE)
      )
    )

  val modelsClient: SiwcModelsClient = SiwcModelsClient()

  /** 初回サインインの案内を閉じたか。 */
  val planWelcome: SiwcPlanWelcome =
    SiwcPlanWelcome(
      SharedPreferencesSiwcPlanWelcomeStore(
        context.applicationContext.getSharedPreferences(
          SharedPreferencesSiwcPlanWelcomeStore.FILE_NAME,
          Context.MODE_PRIVATE,
        )
      )
    )

  companion object {
    @Volatile private var instance: SiwcDependencies? = null

    fun get(context: Context): SiwcDependencies =
      instance ?: synchronized(this) { instance ?: SiwcDependencies(context).also { instance = it } }
  }
}
