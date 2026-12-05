package com.yutakobayashi.yosuga.data.card

import android.telephony.PhoneNumberUtils
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.ConfirmationResult
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.DuplicateDetector
import com.yutakobayashi.yosuga.domain.DuplicateMatch
import com.yutakobayashi.yosuga.domain.DuplicatePair
import com.yutakobayashi.yosuga.domain.Uid

/**
 * 保存済みの名刺から、同じ人かもしれない名刺を探す（ADR 0019）。
 *
 * 判定そのものは [DuplicateDetector] が行い、このクラスは保存済みの名刺と「別人」の組を読んで渡す。
 */
class DuplicateFinder(private val cards: CardRepository) {
  private val detector = DuplicateDetector(::phoneKey)

  /**
   * 名刺画像 [sourceImage] の候補 [candidates] それぞれについて、いちばん強い一致。キーは候補の位置。
   *
   * 同じ名刺画像から保存済みの名刺は比べない。解析し直した結果は、それらを置き換えるため。
   */
  suspend fun matches(sourceImage: ContentHash, candidates: List<Candidate>): Map<Int, DuplicateMatch> {
    val all = cards.savedCards()
    val keptSeparate = cards.keptSeparate()
    // 解析し直した候補は、この名刺画像の保存済みの名刺を置き換える。その名刺と「別人」と答えた相手は、候補にも出さない。
    val previous = all.filter { it.sourceImage == sourceImage }.map { it.card.uid }
    val saved =
      all
        .filter { it.sourceImage != sourceImage }
        .map { it.card }
        .filter { other -> previous.none { setOf(it, other.uid) in keptSeparate } }
    if (saved.isEmpty()) return emptyMap()
    return buildMap {
      candidates.forEachIndexed { index, candidate ->
        val card = (candidate.confirm(Uid.random()) as? ConfirmationResult.Confirmed)?.card ?: return@forEachIndexed
        detector.find(card, saved, keptSeparate).firstOrNull()?.let { put(index, it) }
      }
    }
  }

  /** 保存済みの名刺どうしで、同じ人かもしれない組。強い順。 */
  suspend fun pairs(): List<DuplicatePair> = detector.pairs(cards.savedCards().map { it.card }, cards.keptSeparate())

  companion object {
    /** 携帯番号の比較用のキー。日本の番号として E.164 にそろえ、できなければ数字だけにする。 */
    fun phoneKey(number: String): String? =
      PhoneNumberUtils.formatNumberToE164(number, "JP") ?: number.filter(Char::isDigit).takeIf { it.length >= 7 }
  }
}
