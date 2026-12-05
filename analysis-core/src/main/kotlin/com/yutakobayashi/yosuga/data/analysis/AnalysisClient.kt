package com.yutakobayashi.yosuga.data.analysis

/** 解析が失敗した理由。認証方式ごとの解析クライアントで共通に使う（ADR 0007）。 */
enum class AnalysisFailure {
  /** 401 / 403。資格情報が誤っているか権限がない。 */
  Authentication,

  /**
   * 接続を張れず、リクエストを送らなかった（名前解決の失敗・オフライン・接続のタイムアウトなど）。
   *
   * [Network] と分けるのは、相手に何も届いていないと言い切れるためである。送り直しても、同じ名刺画像に
   * 2 回の要求が出ることは無い（ADR 0023）。
   */
  NotSent,
  /** リクエストを送ったあと、応答を最後まで受け取れなかった（途中切断・タイムアウトなど）。相手が処理したかは分からない。 */
  Network,

  /** 429。レート制限または利用上限に達した。 */
  RateLimited,

  /**
   * 契約中のプランの利用上限に達した。時間を置けば使えるほか、別の認証方式に切り替えて解析できる。
   *
   * [RateLimited] と分けるのは、待つ時間の長さと、別の認証方式という代わりの手段がある点で、利用者に示す
   * 次の行動が異なるため。UI は分類だけを見て文言を選ぶので、表示を分けるには分類を分ける。
   */
  UsageLimitReached,

  /** 利用状況やアカウントの情報を一時的に確認できなかった（503）。資格情報は残し、時間を置いて利用者が再試行する。 */
  TemporarilyUnavailable,

  /** サインインしたアカウント・ワークスペースでは、プランで解析を使えない。同じ要求やサインインを繰り返しても直らない。 */
  AccountNotEligible,

  /** 地域などのポリシーや付与された権限の制限で、要求が受け付けられなかった（403）。サインインし直しても直らない。 */
  Restricted,

  /** 保存済みのサインインが使えない（トークンを更新できない、または接続先が 401 を返した）。サインインし直す。 */
  ReauthenticationRequired,

  /** サインインは有効だが、プランを使う許可が無い（同意で断った、またはスコープが足りない）。設定で許可し直すか、別の接続を選ぶ。 */
  PlanUsageNotAllowed,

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
  /**
   * [images] を 1 回の要求で解析する。
   *
   * [images] は名刺画像 1 枚か、両面の名刺の表と裏の 2 枚をこの順に並べたもの（ADR 0014）。
   */
  suspend fun analyze(images: List<AnalysisImage>): AnalysisClientResult

  /** 解析に使うモデルの名前。解析の由来として記録する（ADR 0017）。名前を持たなければ `null`。 */
  val model: String? get() = null

  companion object {
    /** モデルの名前 [model] を持つ解析クライアントを作る。 */
    fun of(model: String?, analyze: suspend (List<AnalysisImage>) -> AnalysisClientResult): AnalysisClient =
      object : AnalysisClient {
        override val model: String? = model

        override suspend fun analyze(images: List<AnalysisImage>): AnalysisClientResult = analyze(images)
      }
  }
}

/** 現在の設定から解析クライアントを返す。設定が未完了なら `null` を返す。 */
fun interface AnalysisClientProvider {
  suspend fun analysisClient(): AnalysisClient?
}
