package dev.yutakobayashi.tansu.data.analysis

/** 解析が失敗した理由。認証方式ごとの解析クライアントで共通に使う（ADR 0007）。 */
enum class AnalysisFailure {
  /** 401 / 403。資格情報が誤っているか権限がない。 */
  Authentication,

  /** タイムアウト・名前解決失敗・オフライン・途中切断など、応答を最後まで受け取れなかった。 */
  Network,

  /** 429。レート制限または利用上限に達した。 */
  RateLimited,

  /** 応答が期待した形でない。スキーマ不一致・パース不能のほか、上記以外の 2xx でない応答を含む。 */
  InvalidResponse,

  /** 名刺画像を画像として読めず、リクエストを送らなかった。 */
  UnreadableImage,
}

sealed interface AnalysisClientResult {
  data class Read(val cards: List<ReadCard>) : AnalysisClientResult

  data class Failed(val failure: AnalysisFailure) : AnalysisClientResult
}

/** 解析リクエストに載せる画像。[bytes] は名刺画像そのもの、または縮小した複製。 */
class AnalysisImage(val bytes: ByteArray, val mimeType: String)

/**
 * 資格情報と接続先を束ねた解析クライアント。
 *
 * 呼び出す側は資格情報の型もプロトコルも知らない（ADR 0007）。1 回の [analyze] で HTTP リクエストを
 * 高々 1 回だけ送り、自動リトライはしない。
 */
fun interface AnalysisClient {
  suspend fun analyze(image: AnalysisImage): AnalysisClientResult
}

/** 現在の設定から解析クライアントを返す。設定が未完了なら `null` を返す。 */
fun interface AnalysisClientProvider {
  suspend fun analysisClient(): AnalysisClient?
}
