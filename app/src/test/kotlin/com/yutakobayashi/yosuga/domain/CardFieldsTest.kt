package com.yutakobayashi.yosuga.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class CardFieldsTest {
  private val uid = Uid.random()

  private fun card(fn: String, details: CardDetails = CardDetails.EMPTY) = Card.of(uid, PropertyValue.of(fn)!!, details)

  @Test
  fun differingFieldsAreFoundPerProperty() {
    val before = card("山田 太郎", CardDetails.fromRaw(org = "株式会社サンプル商事", tel = listOf("03-0000-0000")))
    val after = card("山田 太郎", CardDetails.fromRaw(org = "サンプル商事", tel = listOf("03-0000-0000"), note = "メモ"))

    assertEquals(setOf(CardField.Org, CardField.Note), after.fieldsDifferingFrom(before))
    assertEquals(emptySet<CardField>(), before.fieldsDifferingFrom(before))
  }

  @Test
  fun onlyTheChosenFieldsAreTakenFromTheOtherCard() {
    // 解析し直した読み取りに、手で直した値を重ねる（ADR 0024）。
    val read = card("山田 太朗", CardDetails.fromRaw(org = "サンプル商亊", title = "部長", email = listOf("new@example.com")))
    val edited = card("山田 太郎", CardDetails.fromRaw(org = "株式会社サンプル商事", email = listOf("old@example.com")))

    val merged = read.withFieldsFrom(edited, setOf(CardField.Fn, CardField.Org))

    assertEquals("山田 太郎", merged.fn.value)
    assertEquals("株式会社サンプル商事", merged.details.org?.value)
    // 選んでいない項目は、新しい読み取りのまま。
    assertEquals("部長", merged.details.title?.value)
    assertEquals(listOf("new@example.com"), merged.values(CardField.Email))
    assertEquals(uid, merged.uid)
  }

  @Test
  fun everyFieldCanBeReadAndReplaced() {
    val full =
      card(
        "山田 太郎",
        CardDetails.fromRaw(
          fnAlt = "Taro Yamada",
          n = "山田;太郎;;;",
          org = "株式会社サンプル商事",
          orgAlt = "Sample Trading",
          orgUnit = "営業部",
          title = "部長",
          tel = listOf("03-0000-0000"),
          telCell = listOf("090-0000-0000"),
          fax = listOf("03-0000-0001"),
          email = listOf("taro@example.com"),
          adr = "東京都千代田区架空町1-2-3",
          url = listOf("example.com"),
          social = listOfNotNull(SocialProfile.of("X", "@taro_sample")),
          note = "メモ",
        ),
      )
    val empty = card("別の名前")

    for (field in CardField.entries) {
      assertEquals(field.name, 1, full.values(field).size)
      assertEquals(field.name, full.values(field), empty.withFieldsFrom(full, setOf(field)).values(field))
    }
    assertEquals(CardField.entries.toSet(), full.fieldsDifferingFrom(empty))
  }
}
