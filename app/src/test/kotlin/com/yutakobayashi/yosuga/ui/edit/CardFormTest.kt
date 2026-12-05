package com.yutakobayashi.yosuga.ui.edit

import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.SocialProfile
import com.yutakobayashi.yosuga.domain.Uid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CardFormTest {
  private val original =
    Card.of(
      Uid.random(),
      PropertyValue.of("山田 太郎")!!,
      CardDetails.fromRaw(
        fnAlt = "Taro Yamada",
        n = "山田;太郎;;Dr.;Jr.",
        org = "株式会社サンプル商事",
        tel = listOf("03-0000-0000", "03-0000-0002"),
        email = listOf("taro@example.com"),
        url = listOf("example.com"),
        social = listOfNotNull(SocialProfile.of("X", "@taro_sample")),
        note = "1 行目\n2 行目",
      ),
    )

  @Test
  fun formMadeFromACardGivesTheSameCardBack() {
    assertEquals(original, CardForm.of(original).toCard(original))
  }

  @Test
  fun severalValuesAreWrittenOnePerLine() {
    val form = CardForm.of(original)
    assertEquals("03-0000-0000\n03-0000-0002", form.tel)

    val edited = form.copy(tel = " 03-1111-1111 \n\n03-2222-2222\n").toCard(original)!!

    assertEquals(listOf("03-1111-1111", "03-2222-2222"), edited.details.tel.map { it.value })
  }

  @Test
  fun familyAndGivenNamesAreEditedAndTheOtherNamePartsAreKept() {
    val edited = CardForm.of(original).copy(familyName = "山田", givenName = "太朗").toCard(original)!!

    assertEquals("山田;太朗;;Dr.;Jr.", edited.details.n?.value)
  }

  @Test
  fun clearingBothNamesOfACardWithoutOtherPartsRemovesTheStructuredName() {
    val plain = Card.of(original.uid, original.fn, CardDetails.fromRaw(n = "山田;太郎;;;"))

    val edited = CardForm.of(plain).copy(familyName = "", givenName = " ").toCard(plain)!!

    assertNull(edited.details.n)
  }

  @Test
  fun socialProfilesAreNotEditedAndStay() {
    val edited = CardForm.of(original).copy(org = "別の会社").toCard(original)!!

    assertEquals(original.details.social, edited.details.social)
    assertEquals(original.uid, edited.uid)
  }

  @Test
  fun cardCannotBeMadeWithoutAName() {
    assertNull(CardForm.of(original).copy(fn = "  ").toCard(original))
  }
}
