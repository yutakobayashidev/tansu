package com.yutakobayashi.yosuga.data.contacts

import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.SocialProfile
import com.yutakobayashi.yosuga.domain.Uid
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ContactDataTest {
  private val uid = Uid(UUID.fromString("00000000-0000-4000-8000-000000000001"))

  private fun card(details: CardDetails) = Card.of(uid, PropertyValue.of("検証 花子")!!, details)

  @Test
  fun `名刺の項目を、vCard の書き出しと同じ種類の行に写す`() {
    val data =
      ContactData.of(
        card(
          CardDetails.fromRaw(
            fnAlt = "Hanako Kensho",
            n = "検証;花子;;;",
            org = "株式会社見本システムズ",
            orgUnit = "開発部",
            title = "主任",
            tel = listOf("03-0000-0000"),
            telCell = listOf("090-0000-0000"),
            fax = listOf("03-0000-0001"),
            email = listOf("hanako.kensho@example.com"),
            adr = "〒100-0000 東京都千代田区架空町1-2-3",
            url = listOf("www.example.com", "Ver.2.0"),
            note = "メモ",
          ).copy(
            social =
              listOfNotNull(
                SocialProfile.of("X", "@hanako_sample"),
                SocialProfile.of(null, "@unknown"),
              )
          )
        )
      )

    assertEquals("00000000-0000-4000-8000-000000000001", data.uid)
    assertEquals(
      listOf(
        ContactRow(ContactRow.Kind.Name, "検証 花子", listOf("検証", "花子", "", "", "")),
        ContactRow(ContactRow.Kind.Nickname, "Hanako Kensho"),
        ContactRow(ContactRow.Kind.Organization, "株式会社見本システムズ", listOf("開発部", "主任")),
        ContactRow(ContactRow.Kind.PhoneWork, "03-0000-0000"),
        ContactRow(ContactRow.Kind.PhoneMobile, "090-0000-0000"),
        ContactRow(ContactRow.Kind.FaxWork, "03-0000-0001"),
        ContactRow(ContactRow.Kind.Email, "hanako.kensho@example.com"),
        ContactRow(ContactRow.Kind.Address, "〒100-0000 東京都千代田区架空町1-2-3"),
        // URI にできたものだけをウェブサイトにする。SNS のハンドルは、規則のあるサービスならリンクにする（ADR 0011）。
        ContactRow(ContactRow.Kind.Website, "https://www.example.com"),
        ContactRow(ContactRow.Kind.Website, "https://x.com/hanako_sample"),
        // URI にできない印字は、メモに残す。
        ContactRow(ContactRow.Kind.Note, "メモ\nVer.2.0\n@unknown"),
      ),
      data.rows,
    )
  }

  @Test
  fun `要約は、行の順番と空白の違いでは変わらず、値が変われば変わる`() {
    val data = ContactData.of(card(CardDetails.fromRaw(tel = listOf("03-0000-0000"), email = listOf("a@example.com"))))

    assertEquals(data.fingerprint, data.copy(rows = data.rows.reversed()).fingerprint)
    assertEquals(
      data.fingerprint,
      data.copy(rows = data.rows.map { it.copy(value = " ${it.value} ") }).fingerprint,
    )
    assertNotEquals(
      data.fingerprint,
      data.copy(rows = data.rows.map { if (it.kind == ContactRow.Kind.PhoneWork) it.copy(value = "03-9999-9999") else it }).fingerprint,
    )
  }
}
