package com.yutakobayashi.yosuga.data.auth

import android.content.Context
import com.yutakobayashi.yosuga.data.analysis.AnalysisClient
import com.yutakobayashi.yosuga.data.analysis.ChatCompletionsAnalysisClient
import com.yutakobayashi.yosuga.data.settings.AnalysisCredentialsProvider
import kotlinx.coroutines.flow.StateFlow

/**
 * 利用者が用意した API キーと base URL で接続する方式。どのビルドにも含まれる。
 *
 * 保存済みの資格情報を [ChatCompletionsAnalysisClient] に束ねて返す。設定が未完了なら `null` を返す。
 *
 * @param isReady 保存済みの設定が揃っているか。`ByoSettingsRepository.isComplete` を渡す。
 */
class ByoAuthMethod(
  private val credentials: AnalysisCredentialsProvider,
  override val isReady: StateFlow<Boolean>,
  private val client: ChatCompletionsAnalysisClient = ChatCompletionsAnalysisClient(),
) : AuthMethod {
  override val id: String = ID

  override suspend fun analysisClient(): AnalysisClient? {
    val current = credentials.credentials() ?: return null
    return AnalysisClient.of(current.model) { images -> client.analyze(current, images) }
  }

  companion object {
    const val ID = "byo"
  }
}

/** 登録された認証方式を、登録した順に保持する。 */
class AuthMethodRegistry {
  private val registered = LinkedHashMap<String, AuthMethod>()

  val methods: List<AuthMethod>
    get() = registered.values.toList()

  operator fun get(id: String): AuthMethod? = registered[id]

  fun register(method: AuthMethod) {
    require(method.id !in registered) { "認証方式 ${method.id} は登録済み" }
    registered[method.id] = method
  }
}

/**
 * このビルドの認証方式を集める。[byo] を先に登録し、続いて機能フラグで組み込まれた方式を登録する。
 *
 * [registerFlaggedAuthMethods] は Gradle property `yosuga.siwc` に応じて別の source set から入る（ADR 0006）。
 */
fun buildAuthMethodRegistry(byo: ByoAuthMethod, context: Context): AuthMethodRegistry =
  AuthMethodRegistry().apply {
    register(byo)
    registerFlaggedAuthMethods(this, context)
  }
