package dev.yutakobayashi.tansu.siwc

/**
 * SIWC のサインイン状態とアクセストークン。
 *
 * トークンの保存と更新はサインインの処理が実装する。解析クライアントはこの型を通してだけトークンを得る。
 */
interface SiwcSession {
  /** サインイン済みで、トークンを持っているか。 */
  suspend fun isSignedIn(): Boolean

  /**
   * 解析リクエストの送信直前に呼ぶ。期限が切れていれば更新してから返す。
   *
   * サインインしていないか、更新に失敗したら `null` を返す。
   */
  suspend fun freshAccessToken(): String?

  /** サインインしていない状態。トークンの保存を持たないビルドや、テストで使う。 */
  object SignedOut : SiwcSession {
    override suspend fun isSignedIn(): Boolean = false

    override suspend fun freshAccessToken(): String? = null
  }
}
