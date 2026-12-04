package dev.yutakobayashi.tansu.domain

/**
 * 1 人分の未確定の項目集合。レビューの単位。
 *
 * 解析が `FN` を読み取れなかった場合も候補として保持するが、その候補は確定できない。
 *
 * @property qrValues 名刺の QR コードから読んだ値（ADR 0013）。レビュー画面で印を出すためだけに使い、
 *   保存しない。保存した候補を読み直すと空になる。
 */
data class Candidate(
  val sourceImage: ContentHash,
  val fn: PropertyValue?,
  val details: CardDetails = CardDetails.EMPTY,
  val qrValues: Set<QrValue> = emptySet(),
) {
  val isConfirmable: Boolean get() = fn != null

  /** [field] の値 [value] を QR コードから読んだか。 */
  fun isFromQr(field: CardField, value: PropertyValue): Boolean = QrValue(field, value) in qrValues

  /** 候補を名刺として確定する。`FN` が空なら [ConfirmationResult.MissingFn] を返す。 */
  fun confirm(uid: Uid = Uid.random()): ConfirmationResult =
    fn?.let { ConfirmationResult.Confirmed(Card.of(uid, it, details)) }
      ?: ConfirmationResult.MissingFn

  companion object {
    /** 解析結果などの生の文字列から作る。空の値は落とし、値の整形や補完はしない。 */
    fun fromRaw(
      sourceImage: ContentHash,
      fn: String?,
      details: CardDetails = CardDetails.EMPTY,
    ): Candidate = Candidate(sourceImage, PropertyValue.of(fn), details)
  }
}

/** 名刺の項目の種類。QR コードから読んだ値の記録に使う。 */
enum class CardField { Fn, N, Org, OrgUnit, Title, Tel, TelCell, Fax, Email, Adr, Url }

/** QR コードから読んだ値 1 つ。 */
data class QrValue(val field: CardField, val value: PropertyValue)

sealed interface ConfirmationResult {
  data class Confirmed(val card: Card) : ConfirmationResult

  /** `FN` が空のため確定できなかった。 */
  data object MissingFn : ConfirmationResult
}
