package com.yutakobayashi.yosuga.data.auth

import android.content.Context
import com.yutakobayashi.yosuga.siwc.SharedPreferencesSiwcModelStore
import com.yutakobayashi.yosuga.siwc.SharedPreferencesSiwcPlanWelcomeStore
import com.yutakobayashi.yosuga.siwc.SiwcAuthMethod
import com.yutakobayashi.yosuga.siwc.SiwcModelPreference
import com.yutakobayashi.yosuga.siwc.SiwcModelsClient
import com.yutakobayashi.yosuga.siwc.SiwcPlanWelcome
import com.yutakobayashi.yosuga.siwc.SiwcSignInLauncher

/** `yosuga.siwc=true` のビルドに入る。SIWC モジュールの認証方式を登録する。 */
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
