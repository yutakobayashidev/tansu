package com.yutakobayashi.yosuga.data.auth

import com.yutakobayashi.yosuga.data.analysis.AnalysisClientProvider
import kotlinx.coroutines.flow.StateFlow

/**
 * このビルドで選べる認証方式（ADR 0001）。
 *
 * 設定済みなら、資格情報を束ねた解析クライアントを返す（ADR 0007）。SIWC モジュールもこの型を実装する。
 */
interface AuthMethod : AnalysisClientProvider {
  /** 認証方式を区別する識別子。ビルド内で重複しない。 */
  val id: String

  /**
   * 解析クライアントを返せる状態か。BYO なら設定が揃っていること、SIWC ならサインイン済みであること。
   *
   * 解析ボタンの有効条件（AC13）に使う。`true` でも、トークンの更新失敗などで [analysisClient] が
   * 解析に失敗するクライアントを返すことはある。
   */
  val isReady: StateFlow<Boolean>
}
