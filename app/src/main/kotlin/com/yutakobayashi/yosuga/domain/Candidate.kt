package com.yutakobayashi.yosuga.domain

/**
 * 1 人分の未確定の項目集合。レビューの単位。
 *
 * 解析が `FN` を読み取れなかった場合も候補として保持するが、その候補は確定できない。
 *
 * @property qrValues 名刺の QR コードから読んだ値（ADR 0013）。レビュー画面で印を出すために使う。
 *   候補と一緒に保存する。確定した名刺には残さない。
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

/**
 * 名刺の項目の種類。QR コードから読んだ値の記録と、利用者が手で直した項目の記録（ADR 0024）に使う。
 *
 * 名前で保存するので、並べ替えてよいが、名前は変えない。
 */
enum class CardField { Fn, FnAlt, N, Org, OrgAlt, OrgUnit, Title, Tel, TelCell, Fax, Email, Adr, Url, Social, Note }

/** QR コードから読んだ値 1 つ。 */
data class QrValue(val field: CardField, val value: PropertyValue)

sealed interface ConfirmationResult {
  data class Confirmed(val card: Card) : ConfirmationResult

  /** `FN` が空のため確定できなかった。 */
  data object MissingFn : ConfirmationResult
}
