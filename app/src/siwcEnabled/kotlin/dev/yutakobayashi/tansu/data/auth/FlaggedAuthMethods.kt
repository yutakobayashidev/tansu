package dev.yutakobayashi.tansu.data.auth

import dev.yutakobayashi.tansu.siwc.SiwcAuthMethod
import dev.yutakobayashi.tansu.siwc.SiwcSession

/**
 * `tansu.siwc=true` のビルドに入る。SIWC モジュールの認証方式を登録する。
 *
 * サインインとトークンの保存はまだ無いので、サインインしていない状態で登録する。解析クライアントは返さない。
 */
internal fun registerFlaggedAuthMethods(registry: AuthMethodRegistry) {
  registry.register(SiwcAuthMethod(SiwcSession.SignedOut))
}
