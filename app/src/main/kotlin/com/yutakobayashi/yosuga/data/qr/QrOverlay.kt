package com.yutakobayashi.yosuga.data.qr

import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.CardField
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.QrValue

/**
 * 名刺画像の QR コードの値を、AI が読んだ候補に重ねる（ADR 0013）。
 *
 * 連絡先を先に、URL を後に、それぞれ読んだ順に重ねる。連絡先から候補が増えた後の URL は、増えた後の
 * 候補の数で扱いを決める。
 */
object QrOverlay {
  fun apply(candidates: List<Candidate>, codes: List<QrCode>, sourceImage: ContentHash): List<Candidate> {
    var result = candidates
    for (code in codes.filterIsInstance<QrCode.Contact>()) {
      val contact = ContactQrParser.parse(code.rawValue)?.takeUnless { it.isEmpty } ?: continue
      result = overlayContact(result, contact, sourceImage)
    }
    for (code in codes.filterIsInstance<QrCode.Url>()) result = addUrl(result, code.url)
    return result
  }

  /**
   * 氏名（`FN` か `fn_alt`）が一致する候補に重ねる。一致が無く候補が 1 件ならその候補に重ね、
   * それ以外は新しい候補として加える。
   */
  private fun overlayContact(candidates: List<Candidate>, contact: QrContact, sourceImage: ContentHash): List<Candidate> {
    val keys = contact.nameKeys
    val matched =
      candidates.indexOfFirst { candidate ->
        listOfNotNull(candidate.fn, candidate.details.fnAlt).any { QrContact.nameKey(it.value) in keys }
      }
    val target = if (matched < 0 && candidates.size == 1) 0 else matched
    if (target < 0) return candidates + contact.overlay(Candidate(sourceImage, fn = null))
    return candidates.mapIndexed { index, candidate -> if (index == target) contact.overlay(candidate) else candidate }
  }

  private fun sameLocation(a: String, b: String): Boolean = locationKey(a) == locationKey(b)

  private fun locationKey(url: String): String =
    url.trim().lowercase().removePrefix("https://").removePrefix("http://").trimEnd('/')

  /**
   * 候補が 1 件なら、その候補の URL に足す。同じ URL が既にあれば足さない。
   *
   * 印字は `example.com`、QR は `https://example.com/` のように、同じ場所を別の書き方で指すことが多い。
   * スキームと末尾の `/` と大文字小文字の違いだけなら、同じ URL とみなす。印字の値を残す（ADR 0012）。
   */
  private fun addUrl(candidates: List<Candidate>, raw: String): List<Candidate> {
    val candidate = candidates.singleOrNull() ?: return candidates
    val url = PropertyValue.of(raw) ?: return candidates
    if (candidate.details.url.any { sameLocation(it.value, url.value) }) return candidates
    return listOf(
      candidate.copy(
        details = candidate.details.copy(url = candidate.details.url + url),
        qrValues = candidate.qrValues + QrValue(CardField.Url, url),
      )
    )
  }

  /** QR にある項目を QR の値で置き換え、QR に無い項目は候補の値を残す。 */
  private fun QrContact.overlay(candidate: Candidate): Candidate {
    val details = candidate.details
    // `FN` の無い QR（MECARD など）の `N` は、候補に氏名が無いときだけ氏名に使う。並べ方を決められないため。
    val fnFromN = if (fn == null && candidate.fn == null) nameFromN else null
    // QR の氏名が別表記（`fn_alt`）の側に一致したら、QR の氏名は別表記として扱う。
    // 主表記の `FN` と、それに対応する `N` を QR の別表記で上書きしない（ADR 0008）。
    val matchesAlt =
      candidate.fn?.let { QrContact.nameKey(it.value) in nameKeys } != true &&
        details.fnAlt?.let { QrContact.nameKey(it.value) in nameKeys } == true
    val values =
      if (matchesAlt) {
        values().filterTo(HashSet()) { it.field != CardField.Fn && it.field != CardField.N }
      } else {
        values() + listOfNotNull(fnFromN?.let { QrValue(CardField.Fn, it) })
      }
    val replaced = values.mapTo(HashSet()) { it.field }
    return candidate.copy(
      fn = if (matchesAlt) candidate.fn else fn ?: candidate.fn ?: fnFromN,
      details =
        CardDetails(
          fnAlt = if (matchesAlt) fn ?: details.fnAlt else details.fnAlt,
          n = if (matchesAlt) details.n else n ?: details.n,
          org = org ?: details.org,
          orgAlt = details.orgAlt,
          orgUnit = orgUnit ?: details.orgUnit,
          title = title ?: details.title,
          tel = tel.ifEmpty { details.tel },
          telCell = telCell.ifEmpty { details.telCell },
          fax = fax.ifEmpty { details.fax },
          email = email.ifEmpty { details.email },
          adr = adr ?: details.adr,
          url = url.ifEmpty { details.url },
          social = details.social,
          note = details.note,
        ),
      qrValues = candidate.qrValues.filterTo(HashSet()) { it.field !in replaced } + values,
    )
  }
}
