package com.yutakobayashi.yosuga.data.qr

import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.CardField
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.QrValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QrOverlayTest {
  private val hash = ContentHash("0".repeat(64))

  private fun value(raw: String) = PropertyValue.of(raw)!!

  private fun candidate(fn: String?, details: CardDetails = CardDetails.EMPTY) = Candidate.fromRaw(hash, fn, details)

  private fun overlay(candidates: List<Candidate>, vararg codes: QrCode) = QrOverlay.apply(candidates, codes.toList(), hash)

  private val vCard =
    QrCode.Contact(
      "BEGIN:VCARD\nVERSION:3.0\nFN:検証 花子\nTEL;TYPE=cell:090-0000-0000\nEMAIL:hanako@example.com\nEND:VCARD"
    )

  @Test
  fun contactOverlaysTheCandidateWithTheSameNameAndKeepsFieldsTheQrLacks() {
    val other = candidate("山田 太郎")
    val hanako =
      candidate(
        "検証花子",
        CardDetails.fromRaw(org = "株式会社見本システムズ", telCell = listOf("090-0000-OOOO"), email = listOf("hanak0@example.com")),
      )

    val result = overlay(listOf(other, hanako), vCard)

    assertEquals(other, result[0])
    val merged = result[1]
    assertEquals(value("検証 花子"), merged.fn)
    assertEquals(value("株式会社見本システムズ"), merged.details.org)
    assertEquals(listOf(value("090-0000-0000")), merged.details.telCell)
    assertEquals(listOf(value("hanako@example.com")), merged.details.email)
    assertEquals(
      setOf(
        QrValue(CardField.Fn, value("検証 花子")),
        QrValue(CardField.TelCell, value("090-0000-0000")),
        QrValue(CardField.Email, value("hanako@example.com")),
      ),
      merged.qrValues,
    )
    assertFalse(merged.isFromQr(CardField.Org, value("株式会社見本システムズ")))
  }

  @Test
  fun contactMatchesTheAlternateName() {
    val qr = QrCode.Contact("BEGIN:VCARD\nFN:Hanako Kensho\nEMAIL:hanako@example.com\nEND:VCARD")
    val candidates = listOf(candidate("山田 太郎"), candidate("検証 花子", CardDetails.fromRaw(fnAlt = "Hanako Kensho")))

    val result = overlay(candidates, qr)

    assertEquals(2, result.size)
    // 別表記の側に一致した QR の氏名で、主表記の `FN` を上書きしない。
    assertEquals(value("検証 花子"), result[1].fn)
    assertEquals(value("Hanako Kensho"), result[1].details.fnAlt)
    assertFalse(result[1].isFromQr(CardField.Fn, value("Hanako Kensho")))
    assertEquals(listOf(value("hanako@example.com")), result[1].details.email)
  }

  @Test
  fun contactWithoutMatchOverlaysTheOnlyCandidate() {
    val result = overlay(listOf(candidate("検証 華子", CardDetails.fromRaw(title = "主任"))), vCard)

    val merged = result.single()
    assertEquals(value("検証 花子"), merged.fn)
    assertEquals(value("主任"), merged.details.title)
    assertTrue(merged.isFromQr(CardField.Fn, value("検証 花子")))
  }

  @Test
  fun contactWithoutMatchAmongSeveralCandidatesBecomesANewCandidate() {
    val candidates = listOf(candidate("山田 太郎"), candidate("佐藤 一郎"))

    val result = overlay(candidates, vCard)

    assertEquals(3, result.size)
    assertEquals(candidates, result.take(2))
    val added = result[2]
    assertEquals(value("検証 花子"), added.fn)
    assertEquals(listOf(value("hanako@example.com")), added.details.email)
    assertEquals(3, added.qrValues.size)
  }

  @Test
  fun contactWithoutCandidatesBecomesANewCandidateNamedFromMeCardN() {
    val result = overlay(emptyList(), QrCode.Contact("MECARD:N:検証,花子;TEL:03-0000-0000;;"))

    val added = result.single()
    assertEquals(value("検証 花子"), added.fn)
    assertTrue(added.isConfirmable)
    assertTrue(added.isFromQr(CardField.Fn, value("検証 花子")))
    assertEquals(listOf(value("03-0000-0000")), added.details.tel)
  }

  @Test
  fun meCardNameDoesNotReplaceTheNameOfTheMatchedCandidate() {
    val result = overlay(listOf(candidate("Jane Doe")), QrCode.Contact("MECARD:N:Doe,Jane;EMAIL:jane@example.com;;"))

    val merged = result.single()
    assertEquals(value("Jane Doe"), merged.fn)
    assertFalse(merged.isFromQr(CardField.Fn, value("Jane Doe")))
    assertTrue(merged.isFromQr(CardField.N, value("Doe;Jane")))
  }

  @Test
  fun urlIsAddedToTheOnlyCandidate() {
    val only = candidate("検証 花子", CardDetails.fromRaw(url = listOf("https://example.org/")))

    val merged = overlay(listOf(only), QrCode.Url("https://example.com/")).single()

    assertEquals(listOf(value("https://example.org/"), value("https://example.com/")), merged.details.url)
    assertTrue(merged.isFromQr(CardField.Url, value("https://example.com/")))
    assertFalse(merged.isFromQr(CardField.Url, value("https://example.org/")))
  }

  @Test
  fun urlAlreadyPresentIsNotAddedAgain() {
    val only = candidate("検証 花子", CardDetails.fromRaw(url = listOf("https://example.com/")))

    assertEquals(listOf(only), overlay(listOf(only), QrCode.Url("https://example.com/")))
  }

  @Test
  fun urlPrintedWithoutASchemeIsTheSameAsTheOneInTheQrCode() {
    // 印字は `example.com`、QR は `https://example.com/`。同じ場所なので、2 件にしない。印字の値を残す。
    for (printed in listOf("example.com", "Example.com/", "http://example.com")) {
      val only = candidate("検証 花子", CardDetails.fromRaw(url = listOf(printed)))

      assertEquals(printed, listOf(only), overlay(listOf(only), QrCode.Url("https://example.com/")))
    }
  }

  @Test
  fun urlWithADifferentPathIsAdded() {
    val only = candidate("検証 花子", CardDetails.fromRaw(url = listOf("example.com")))

    val merged = overlay(listOf(only), QrCode.Url("https://example.com/profile")).single()

    assertEquals(2, merged.details.url.size)
  }

  @Test
  fun urlIsNotAddedWhenThereAreSeveralCandidates() {
    val candidates = listOf(candidate("山田 太郎"), candidate("佐藤 一郎"))

    assertEquals(candidates, overlay(candidates, QrCode.Url("https://example.com/")))
  }

  @Test
  fun otherValuesAreIgnored() {
    val candidates = listOf(candidate("山田 太郎"))

    assertEquals(candidates, overlay(candidates, QrCode.Other, QrCode.Contact("BEGIN:VCARD")))
  }
}
