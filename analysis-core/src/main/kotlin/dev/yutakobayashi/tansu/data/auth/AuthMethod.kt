package dev.yutakobayashi.tansu.data.auth

import dev.yutakobayashi.tansu.data.analysis.AnalysisClientProvider

/**
 * このビルドで選べる認証方式（ADR 0001）。
 *
 * 設定済みなら、資格情報を束ねた解析クライアントを返す（ADR 0007）。SIWC モジュールもこの型を実装する。
 */
interface AuthMethod : AnalysisClientProvider {
  /** 認証方式を区別する識別子。ビルド内で重複しない。 */
  val id: String
}
