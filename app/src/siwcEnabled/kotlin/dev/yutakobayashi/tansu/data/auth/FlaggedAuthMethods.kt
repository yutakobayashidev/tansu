package dev.yutakobayashi.tansu.data.auth

import dev.yutakobayashi.tansu.siwc.Siwc

/** `tansu.siwc=true` のビルドに入る。SIWC モジュールの認証方式を登録する。 */
internal fun registerFlaggedAuthMethods(registry: AuthMethodRegistry) {
  registry.register(SiwcAuthMethod)
}

private object SiwcAuthMethod : AuthMethod {
  override val id: String = Siwc.AUTH_METHOD_ID
}
