package dev.yutakobayashi.tansu.data.auth

import dev.yutakobayashi.tansu.siwc.SiwcAuthMethod

/**
 * `tansu.siwc=true` のビルドに入る。SIWC モジュールの認証方式を登録する。
 *
 * 認証方式を選ぶ画面がまだ無いので、サインインしていない状態で登録する。解析クライアントは返さない。
 */
internal fun registerFlaggedAuthMethods(registry: AuthMethodRegistry) {
  registry.register(SiwcAuthMethod.signedOut())
}
